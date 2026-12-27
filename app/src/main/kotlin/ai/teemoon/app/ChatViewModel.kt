// ports: teemoon/Views/Chat/ChatView.swift (iOS port pending (1.2.2); backlog #78 cause 3: retryE2EEAndGenerate waits for the re-verify's own fetch, no 10 s cap: afterReverify)
// ports: teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; the reply-end arming of d2d70d45 removed: the transport arms, see OpenAiTransport.kt)
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; generated chat titles: requestTitleIfDue, the send stores no title) (an on-device chat gets no title in 1.2.0: the maintainer 2026-12-10, both apps)
//        teemoon/Inference/ChatGeneration.swift (iOS v1.3.0; generate() — the drive; state lives in ChatGeneration),
//        teemoon/Views/Chat/ChatView.swift (iOS v1.3.0; runPendingSearchRetryIfReady, retry(from:) — the search-offer re-ask only;
//        ANDROID LEADS, issue #67: the offer is also registered app-wide (SearchKeyRetry) so a key from Settings re-asks it)
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; postPrepareRefusal, acceptedDegrade; a refusal before the wire is abandoned, not booked;
//        searchTurnedOff passed to the grounding tools (iOS v1.3.0))
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; the saved reply's sources: GroundingSource.citedOrAll)
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; Think Harder keeps the old reply until the new one lands: ReplySupersession)
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; a re-ask of the first question is not a first message: turnIsReask)
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; confirm re-reads the gate: a refused held-back turn is the kit's gateRefused)
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; F4: a confirmation counts only for its record and reason)
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; F3 residual: Re-verify declines the held-back turn — ChatScreen)
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; Re-verify keeps a held retry pending; the alert comes back after it)
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; a turn that started attestable never leaves unsealed: gateWouldGoPlain)
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; 1.1.1 C1b: a GatewayPinRefused turn marks the record for refetch), (1.2.0: through finishTurn)
//        teemoon/Chat/ChatTitleRequest.swift (iOS v1.3.0), teemoon/Chat/ChatViewModel.swift (iOS v1.3.0) and (the title holds background time; appBecameActive retries a title lost on the way), teemoon/Inference/ChatGeneration.swift (iOS v1.3.0)
//        (ANDROID LEADS, iOS ported: the title request's debug row on its own turn's card only — titleRequestReplyId / titleRequestFor, 2efb0c86)
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; red 0242483f; release/1.1.2 merge 6ede87df: restampIfReasked keeps a sealed question's send
//        time on a Think Harder, audit 1.2.0 LOW 2026-12-09) and the question's sealed flag at send (Message(isE2EE: session.canSeal))
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; reds 5bd2a5cc, c63a7c31: the question's sealed flag is what was sent, set when the
//        turn ends, only raised — settleQuestionSeal). + android-only (audit 1.2.0 whole review, 2026-12-09): a fresh question that
//        went out plain is stored plain although canSeal read true at the tap (iOS keeps the tap's value), and a retry, which writes
//        a new question row here, keeps the retried question's flag (keptSealed)
package ai.teemoon.app

import ai.teemoon.inference.NetworkFailure
import androidx.lifecycle.ViewModel
import ai.teemoon.confidential.TrustSendPolicy
import androidx.lifecycle.viewModelScope
import ai.teemoon.chat.ChatRepository
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.sealedModelWentPlain
import ai.teemoon.providers.Provider
import ai.teemoon.providers.effectiveOmitSystemPrompt
import ai.teemoon.inference.GenerationEngine
import ai.teemoon.inference.GroundingSource
import ai.teemoon.inference.OpenAiTransport
import ai.teemoon.inference.ReasoningControl
import ai.teemoon.inference.ReasoningEffort
import ai.teemoon.inference.SessionAffinity
import ai.teemoon.inference.StreamCallbacks
import ai.teemoon.inference.ToolCallState
import ai.teemoon.inference.ToolRoundPolicy
import ai.teemoon.inference.WireMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ai.teemoon.chat.MessageEntity
import ai.teemoon.confidential.ResponseVerification
import ai.teemoon.confidential.TeeContext
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.LlmError
import ai.teemoon.inference.LocalDefaults
import ai.teemoon.inference.RequestResult
import ai.teemoon.providers.ProviderCapability
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

data class ChatMessage(
    val role: String,
    val text: String,
    val reasoning: String = "",
    val streaming: Boolean = false,
    /** Rendered as a tool card rather than prose. */
    val toolCall: String? = null,
    /** The persisted id, so an offer card and a retry can name a message. */
    val id: String = "",
    val createdAtMs: Long = 0,
    /** The sources the reply cited — persisted on the message, shown as the rail under it. */
    val sources: List<GroundingSource> = emptyList(),
    val isE2EE: Boolean = false,
    /** How long the reply took (Message.generatingTime) — the thinking disclosure's "thought for 4s". */
    val generatingTimeMs: Long? = null,
    /** Its images (IMAGES.md §5): re-encoded, with a thumbnail for the bubble. */
    val images: List<ChatImage> = emptyList(),
    /**
     * The reply's marker id (conformance/reply-machine.json): shown under it in the session when its turn ended stopped,
     * cut short, undecryptable or unfinished, and read back from the saved status on reopen (ReplyStatus.reloadMarker).
     * The words are ReplyMarkerCopy's.
     */
    val marker: String? = null,
    /**
     * The reply's sentBeforeConfirmed value ("pending|<recordKey>" / "failed|<recordKey>"), as stored: its mark line
     * (SentBeforeConfirmed.mark; the words are ReplyMarkerCopy's) shows until a pass clears it.
     */
    val sentBeforeConfirmed: String? = null,
    /** A reply's saved status (messages.status; null = a row from before the column, read as complete). */
    val status: String? = null,
)

/** One image of a message: an attachments row ([path] empty until its file is stored). */
data class ChatImage(val id: String, val mime: String, val width: Int, val height: Int, val path: String, val thumbnail: ByteArray) {
    override fun equals(other: Any?) = other is ChatImage && id == other.id && path == other.path && width == other.width && height == other.height
    override fun hashCode() = id.hashCode()
}

/** A declined question on its way back to the composer: its text and its images, as they were picked. */
data class ReturnedQuestion(val text: String, val images: List<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded>)

/** The setup, address and model that answer at this place. */
internal val Provider.answering: String get() = listOf(id, endpoint, model).joinToString("\n")

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    /**
     * While a Think Harder turn generates, the level its request sent ("high", or the pick when that is higher), from
     * the same fields the transport puts in the body; the chip shows it in place of the pick (developer mode, the maintainer
     * 2026-11-14: "for the duration of a think harder, the composer should show the actual reasoning level"). Null on
     * every other turn, and as the turn ends, stops or fails, or the model refuses the level.
     */
    val thinkHarderLevel: String? = null,
    val error: String? = null,
    /**
     * A line under the transcript with NO retry on any row (the final check of the hardened-tip round, H1): what it is about is not in the
     * chat — a question whose phone-only mark couldn't be saved went back to the composer. Cleared by the next send.
     */
    val notice: String? = null,
    /** The phone model the question [notice] is about was meant for: the line's retry goes there, never to the active place. */
    val noticeModel: String? = null,
    val isStreaming: Boolean = false,
    /**
     * The streaming reply's answer is finished and only its end is still due (5 s at most, StreamTimeouts.AFTER_FINISH_MS): for the person the turn is
     * over. No chip shows, and send is back; a message sent now goes out once the end is in or given up.
     */
    val isReplyFinished: Boolean = false,
    /** A send, a retry or a Think Harder waits for a stopped turn to wind down: it is the chat's next turn. */
    val isSendWaiting: Boolean = false,
    /**
     * prepareTurn is holding this turn's send (S32; iOS ChatGeneration.waitingForVerification (iOS v1.3.0)): the reply
     * placeholder reads "waiting for verification…", never thinking. Set at the tap only for a place whose gate waits
     * (ATTESTATION), so a plain-TLS or on-device turn never flashes it (TLA+ WaitingOnlyWhenTheGateCanHold).
     */
    val waitingForVerification: Boolean = false,
    val awaitingModel: Boolean = false,
    /**
     * The provider whose model has written nothing yet for the request in flight, or about to go: the chip reads "waiting for <it>…" and
     * thinking only once this is null. Set at the tap and again for each request; cleared by that request's first text, reasoning or
     * answer ([StreamCallbacks.onModelStarted]). Null for the phone's own model.
     */
    val waitingOn: String? = null,
    /** near.ai answered "busy" and the message is waiting to be tried again, or is on its way again (BusyCopy.WAITING). */
    val providerBusy: Boolean = false,
    /** Think Harder's old reply, dimmed until the new one shows text (ChatGeneration.superseding, mirrored for the screen). */
    val superseding: ReplySupersession = ReplySupersession(),
    /** A retry found no place: the screen shows the composer's "no provider configured" alert, then calls [ChatViewModel.placeRequestShown]. */
    val needsPlace: Boolean = false,
    /** The place has no model: nothing was sent and nothing changed. The chat opens its models ([ai.teemoon.chat.SendPrep.BLOCKED_NO_MODEL]). */
    val needsModel: Boolean = false,
    /**
     * Verdicts were still pending at the settle timeout with the seal in hand: the screen asks the still-checking
     * question (near-send-gate-rule), then calls [ChatViewModel.hardwareConfirmShown].
     */
    val hardwareConfirmRequested: Boolean = false,
    /** Which ask [hardwareConfirmRequested] is: it moves each time the question is raised, so one asked again inside its own answer is drawn again. */
    val askSerial: Int = 0,
    /** How often a still-checking question went down because the checks it waited for had ended: the screen closes it. */
    val askEnded: Int = 0,
    /** What was still pending when the settle timeout asked (S30): picks the question; read only while [hardwareConfirmRequested]. */
    val pendingAskKind: ai.teemoon.confidential.ConfidentialSession.PendingKind = ai.teemoon.confidential.ConfidentialSession.PendingKind.HARDWARE,
    /**
     * A question the still-checking ask returned to the composer (reply-machine.json "returned": declined on a fresh
     * send). The chat screen merges it with whatever is in the composer (ComposerReturn) and clears this.
     */
    val returnedQuestion: ReturnedQuestion? = null,
    /** A send with images to a model that cannot see them was refused (IMAGES.md §4); the screen says why. */
    val imageRefusal: String? = null,
    /** This turn's images that were not sent (older than the newest 4 / 8 MiB, or a model that cannot see images). */
    val imagesLeftOut: String? = null,
    /** Sources found this turn, for the rail. */
    val sources: List<GroundingSource> = emptyList(),
    val isExecutingTools: Boolean = false,
    /** Web-search offer cards, by the assistant message they sit under. */
    val offers: Map<String, String> = emptyMap(),
    /** The developer card's payload for the last request. */
    val lastRequestDebugInfo: LastRequestDebugInfo? = null,
    /** This chat's title request (CHAT_TITLES.md "Honesty"): its own card under the turn's, never in its place. [ChatViewModel.send] never touches it. */
    val titleRequestDebugInfo: LastRequestDebugInfo? = null,
    /** The reply whose end made the title request due (the first reply; on-device it runs at leave time, still that reply's). */
    val titleRequestReplyId: String? = null,
    /** The error card's payload; `error` is its one-line form. */
    val lastError: LlmError? = null,
    /** The place [lastError]'s turn went to ([answering]): the web-search retry is about its model alone. Read only beside [lastError]. */
    val lastErrorPlace: String? = null,
    /** When the turn in flight started, for the activity chip's elapsed seconds. */
    val turnStartedAtMs: Long? = null,
    /** The turn in flight runs on the phone, so an engine load can stand in for "thinking" (EngineLoadLine). */
    val turnOnDevice: Boolean = false,
    /** The persisted thread has been read (restore ran, even for an empty thread): before that the transcript shows nothing, not the moon. */
    val loaded: Boolean = false,
) {
    /** One turn at a time: while this is true no retry and no Think Harder is offered, and neither starts. */
    val isTurnUnderWay: Boolean get() = isStreaming || isSendWaiting

    /** The composer offers stop, and takes no message. */
    val isAnswering: Boolean get() = isStreaming && !isReplyFinished

    /**
     * The title request row for the developer card under [replyId]: only the card of the turn that fired it. The card is drawn
     * under the last reply, and the title request is kept for the whole chat, so drawn unconditionally it rode every later
     * turn's card (fix/120-title-row-turn, the maintainer 2026-12-01). iOS ported this: TitleRequestDebug.row(forTurnEndingWith:) (b2c5f574).
     */
    fun titleRequestFor(replyId: String): LastRequestDebugInfo? = titleRequestDebugInfo?.takeIf { titleRequestReplyId == replyId }
}




/**
 * A COLLECTOR, not an engine. The tool-round loop, the budget, the exhausted
 * notice, the reasoning fallback and containment all live in GenerationEngine —
 * where iOS keeps them — so there is one loop to keep in step with the Swift,
 * not two. Per-turn state is [ChatGeneration]; this class drives it.
 */
class ChatViewModel(
    private val repo: ChatRepository? = null,
    private val threadId: String? = null,
    private val provider: () -> Provider? = { null },
    /** The stored API key for a provider — the Keystore, read at send time so a rotation takes effect on the next turn. */
    private val credential: (Provider) -> String = { "" },
    /** Brave Search key, or null when grounding is off. Keyless still attaches the tool (see ChatGeneration.makeGroundingTools). */
    private val groundingKey: () -> String? = { null },
    /** A key is stored and the web chip is off: on device that sends no tool (ChatGeneration.makeGroundingTools). */
    private val searchKeyTurnedOff: () -> Boolean = { false },
    /** android-only: the equipped local model's KV window, which sizes the search payload (docs/ANDROID_NATIVE.md); null for a cloud model. */
    private val localContextTokens: (Provider) -> Int? = { null },
    /** The attestation session: it opens and closes every turn's E2EE bookkeeping; this class never writes those fields. */
    private val session: ConfidentialSession? = null,
    /** "Recently used" means used — fired when a model first produces output, not when it is picked (iOS: ChatGeneration.onFirstToken). */
    private val onFirstToken: (Provider) -> Unit = {},
    /** The user's system prompt, resolved per turn ({{datetime}}). */
    private val systemPrompt: () -> String = { "" },
    /** A key accepted through the offer card: stored, and grounding switched on (AppState.setBraveKey). */
    private val onBraveKey: (String) -> Unit = {},
    /** Asks Brave about a key pasted into an offer card. */
    private val checkSearchKey: suspend (String) -> ai.teemoon.inference.BraveWebSearchTool.KeyCheckResult = { ai.teemoon.inference.BraveWebSearchTool.checkKey(it) },
    private val now: () -> Long = { System.currentTimeMillis() },
    /**
     * iOS ChatGeneration.makeLanguageModel: a test's scripted transport in place of the network one. [place] is the turn's
     * own provider (read once at send); the builder takes key, header, params and effort from it, never from the selection
     * now (AppState.transportFor).
     */
    private val makeTransport: ((place: Provider, endpoint: String, model: String, context: TeeContext?, events: StreamCallbacks, effort: ReasoningEffort?, affinityID: String?) -> GenerationTransport)? = null,
    /** How hard the provider's model can be asked to think (AppState.reasoningControl); a test passes its own. */
    private val reasoningControl: (Provider) -> ReasoningControl = { ReasoningControl.resolve(it, null, null) },
    /** Awaited before a turn is resolved: a self-hosted server's kind, learned on its first send (AppState.firstSendKind). */
    private val beforeSend: suspend (Provider) -> Unit = {},
    /** IMAGES.md §4: whether the place's model takes images, from its catalogue row; unknown is no. */
    private val canSeeImages: (Provider) -> Boolean = { false },
    /** Before a photo is refused: a home model's own machine asked once (AppState.recheckHomeImages, iOS). */
    private val recheckHomeImages: suspend (Provider) -> Boolean = { false },
    /** Whether the phone has a network: Android's offline phone fails DNS like an unreachable host, so the card asks (NetworkFailure). */
    private val isOnline: () -> Boolean = { true },
    /** A stored image's bytes (its file), or null when it cannot be read — it is then left out like an old one. */
    private val imageBytes: (ChatImage) -> ByteArray? = { null },
    /** Which key a place has, as a number that moves when it is written or removed (ProviderCredentials.keyRevision); never the key. */
    private val keyRevision: (Provider) -> Int = { 0 },
    /** Settings → chats → generate chat titles (default on; AppSettings.generatedTitlesEnabled). Read when a turn ends and again when a held title starts. */
    private val generatedTitlesEnabled: () -> Boolean = { true },
    /**
     * The title request's transport (AppState.titleTransportFor: HTTP, sealed when the context carries a peer); null sends no
     * title. The app's one host passes it (MainActivity); a test passes a fake. Null took the place's own HTTP path
     * ([ChatTitleRequest.liveTransport]) until 1.2.2 (#109): every unit test built on a repo with an untitled thread row and no
     * title transport then sent its first reply to the place's real endpoint, from a coroutine nobody awaited.
     */
    private val makeTitleTransport: ChatTitleRequest.MakeTransport? = null,
    /** The app's one pending search retry (AppState.searchRetry): a key accepted from any route re-asks the offer's question. */
    private val searchRetry: SearchKeyRetry? = null,
    /**
     * Returns once this chat's thread row is written (ChatStoreWork.ready): "new chat" hands over the id at once and writes
     * the row off the main thread (1.2.2), so every write here waits on it first — a message needs its thread (the foreign key).
     */
    private val threadReady: suspend () -> Unit = {},
    /** #65 4a: the app's one held-send machine (AppState.heldSends); null holds nothing (tests, previews). */
    private val heldSends: ai.teemoon.chat.HeldSendMachine? = null,
    /**
     * #65 4a rule 4: whether a turn is live in ANOTHER chat (AppState.openChats, this one left out: [turnLive] is its own);
     * a held release never starts beside one, and a confirmed "send anyway" refuses rather than run beside one (F1).
     */
    private val anyTurnLive: () -> Boolean = { false },
    /**
     * A phone model's place when it runs on the phone now (installed, not downloading); null when it is missing or still
     * arriving. The user's own retry of a phone-only question goes to the model it was asked of through this, whatever
     * place is active, or is held again (the maintainer's call, 2026-12-18). Null: none is ready (tests, previews).
     */
    private val phonePlace: (modelID: String) -> Provider? = { null },
    /**
     * Item 6 (the maintainer's call, 2026-12-18): whether a phone model can EVER run on this phone — it is in this phone's
     * catalogue (AppState.localCatalog). One that can't (gone from the catalogue in an update, or a chat from another phone)
     * never answers its not-sent question: the row says so and offers "remove", not a retry that would only hold again.
     */
    private val phoneCanRun: (modelID: String) -> Boolean = { ai.teemoon.providers.LocalModelCatalog.model(it) != null },
    /**
     * The chat's delete was TAPPED (AppState.deletingThreads), whether or not it has landed: every send guard reads it (pm's
     * parity round, 2026-12-18, iOS 14–16). [threadDeleted] covers a view model told at the tap; this covers one built after.
     */
    private val isDeleted: () -> Boolean = { false },
    /** How much of its random part a wait for a busy near.ai is shortened by, 0 until 1 ([ai.teemoon.inference.BusyRetry.JITTER]). */
    private val busyJitter: () -> Double = kotlin.random.Random::nextDouble,
    /**
     * Whether [Provider] is still a saved place with the model and address a tap read (1.2.2): a place deleted, or edited in a form,
     * while a send waits is no longer the place that was tapped for, selected or not. The host answers from its list of places; the
     * default (tests, previews) has no list, so every place stands.
     */
    private val placeStands: (Provider) -> Boolean = { true },
    /**
     * Whether [Provider] is still a saved place at the address it had, whatever model is picked there now (1.2.2): what a running turn's later
     * requests and its title are held to. Picking another model leaves a running turn at its place; deleting the place or changing its
     * address does not.
     */
    private val addressStands: (Provider) -> Boolean = placeStands,
) : ViewModel() {

    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    val generation = ChatGeneration().also { it.isNetworkSatisfied = isOnline }
    private val writes = kotlinx.coroutines.sync.Mutex()

    /**
     * A store delete of exact rows; only once it is DURABLE do their phone-only marks go (HeldSendMachine.forgetRows; the
     * maintainer's design call, 2026-12-19: as iOS, every removal drops marks only after its delete saved). Nothing on the send
     * path prunes a mark by absence from the transcript or a snapshot any more: every such prune lost a mark to some window —
     * a delete still queued, a retry not yet committed, a delete that threw. A delete that throws keeps the marks, and the
     * held-send state reads unreadable for this process (storeFault); one cancelled (the chat closed) keeps them without a
     * fault; the chat deleted meanwhile took the rows with it. Orphans (a kill or a cancel between a delete and its forget)
     * go at the launch sweep (AppState).
     */
    private fun deleteDurably(ids: Collection<String>, write: suspend (ai.teemoon.chat.ChatRepository, String) -> Unit = { r, _ -> r.deleteReplies(ids.toList()) }) {
        val tid = threadId ?: return
        // the write runs even with nothing to forget (a kept unsent row's FAILED rewrite rides on it)
        viewModelScope.launch {
            // cancelled (the chat closed, its scope cleared): not a storage fault — the marks stay, and the launch sweep drops
            // them if the delete never landed (the maintainer's call, 2026-12-19). Only a delete that throws faults.
            val ok = storeAwait(write)
            if (ok) { if (ids.isNotEmpty()) heldSends?.forgetRows(tid, ids.toSet()) } else if (!threadGone && storeHasChat(tid)) heldSends?.storeFault()
        }
    }

    /**
     * Whether a write that failed left rows behind that no mark may cover. A chat the store no longer has took its rows with it
     * (the cascade): a write to it fails on the foreign key, and nothing of it is left to protect. It read as a store fault, and one
     * chat wiped under its open screen made the held questions "can't be read", web search off, until the app was restarted
     * (1.2.2). A store that can't answer counts as having it.
     */
    private suspend fun storeHasChat(tid: String): Boolean =
        try { repo?.hasThread(tid) != false } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { true }

    // MARK: - The reply machine (conformance/reply-machine.json, ReplyMachine.kt): the only writer of a reply's status.
    // Every turn event goes through [fire]; the effects it returns are applied here, and a callback for a generation
    // that is not the live one changes nothing (G1/G2/G6). The machine itself never touches the store or the screen.

    private val replies = ai.teemoon.chat.ReplyMachine()
    /** The text the reply machine holds for the live turn (tests: it must not grow with every streamed chunk). */
    internal val replyMachineText: String? get() = replies.liveText
    private var lastGeneration = 0

    /** What a generation's row is written from: its id and thread, and what the turn has gathered so far. */
    private class ReplyRowContext(val rowId: String, val threadId: String, var createdAtMs: Long) {
        /** [held]: words of the reply not shown yet, since they could become its provider's markup ([StreamCallbacks.onTextHeld]); they are its own when it ends here. */
        var text = ""; var held = ""; var sourcesJson: String? = null; var sealed = false; var elapsedMs: Long? = null
        /** The question this reply answers, kept so a declined fresh send can go back to the composer whole. */
        var questionId: String? = null; var questionText = ""; var questionImages: List<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded> = emptyList()
        /**
         * The question a Think Harder re-asked (#65 lows3): the live reply's turn record, so [pairing] and [afterQuestion] never
         * fall back to position for it. Kept apart from [questionId], which a declined fresh send hands back to the composer.
         */
        var reaskedQuestionId: String? = null
        /** The question this turn's reply answers: its own send's, or the one it re-asked. */
        val answers: String? get() = questionId ?: reaskedQuestionId
        /** Think Harder's save: the old reply deleted, the question restamped and this one saved, in one transaction. */
        var supersedeSave: ((MessageEntity) -> Unit)? = null
        /** A retry's question write (the old turn deleted, the question saved again): held until the machine commits it. */
        var heldQuestion: (() -> Unit)? = null
        /** A retry ended before its request went out with a reply to restore: the chat as it was before the retry. */
        var undo: (() -> Unit)? = null
        /** This turn takes nothing out of the store and writes no row ([refuseIfTheTapNoLongerStands]): the machine's row effects are not applied. */
        var writesNothing = false
        /** A retry or think harder: its effort, so a Re-verify that declines it can keep it for a later "send anyway". */
        var retryEffort: ReasoningEffort? = null
        /** The gate save ran for this row (a sealed send): its time is the gate's. */
        var gateSaved = false
        /** Whether this turn's request went out sealed: null until it is about to leave (nothing sent), then what it carried. */
        var sentSealed: Boolean? = null
        /** The question's own store write, or null when this turn writes none (Think Harder); false: it could not be stored. */
        var questionWrite: Deferred<Boolean>? = null
        /** The request was handed to the engine. Until then a failed write of this turn's rows is the turn's refusal, not a crash. */
        var left = false
        /**
         * Nothing of this turn left the phone, or its card says so (iOS neverLeft, 2026-12-24): its reply never carries "sent while near.ai's hardware was still being checked".
         * A turn that may have left keeps it.
         */
        var neverLeft = false
    }
    private val replyRows = HashMap<ai.teemoon.chat.ReplyGeneration, ReplyRowContext>()

    private fun nextGeneration() = ai.teemoon.chat.ReplyGeneration(++lastGeneration)

    /** A row the machine names (a reply this view model did not start, e.g. read from the store): a generation of its own. */
    private fun generationOfRow(rowId: String): ai.teemoon.chat.ReplyGeneration =
        replyRows.entries.firstOrNull { it.value.rowId == rowId }?.key
            ?: nextGeneration().also { replyRows[it] = ReplyRowContext(rowId, threadId ?: "", 0) }

    private fun isLive(g: ai.teemoon.chat.ReplyGeneration) = replies.live == g

    /** Sends [event] to the machine and applies what it returns. */
    private fun fire(event: ai.teemoon.chat.ReplyEvent): List<ai.teemoon.chat.ReplyEffect> {
        val before = replies.live
        val effects = replies.handle(event)
        var savedBySupersede = false
        var lastRow: String? = null
        for (e in effects) when (e) {
            is ai.teemoon.chat.ReplyEffect.PersistRow -> if (replyRows[e.generation]?.writesNothing != true) {
                // an unsent retry commits (its request goes out, or it ends with nothing to restore): its question first
                replyRows[e.generation]?.let { ctx -> ctx.heldQuestion?.let { ctx.heldQuestion = null; it() } }
                lastRow = replyRows[e.generation]?.rowId; savedBySupersede = persistRow(e.generation, e.row)
            }
            is ai.teemoon.chat.ReplyEffect.DeleteRows -> if (!savedBySupersede && replyRows[before]?.writesNothing != true) {
                val ids = e.generations.mapNotNull { replyRows[it]?.rowId }
                // a question kept in its chat as unsent keeps its reply row as FAILED, empty and unsealed: a relaunch reads it
                // back as "didn't finish" with the retry, as every other unsent turn (review of the pin-refusal round, item 8)
                val kept = keptUnsentRow?.takeIf { it.rowId in ids }; keptUnsentRow = null
                deleteDurably(ids - setOfNotNull(kept?.rowId)) { r, _ -> r.deleteReplies(ids - setOfNotNull(kept?.rowId))
                    kept?.let { k -> r.addMessage(k.rowId, k.threadId, "assistant", "", k.createdAtMs, isE2EE = false, status = ai.teemoon.chat.ReplyStatus.FAILED.rawValue) } }
            }
            is ai.teemoon.chat.ReplyEffect.PersistSentBeforeConfirmed -> Unit   // written with the row it belongs to
            // declined on a fresh send: the question leaves the chat and the store and goes back to the composer; the
            // deleteRows that follows takes its reply row. Nothing is persisted and no marker is shown.
            is ai.teemoon.chat.ReplyEffect.ReturnQuestionToComposer -> returnToComposer(e.generation)
            // the question is written by send() itself, before the machine starts (so a retry's delete can't take it)
            is ai.teemoon.chat.ReplyEffect.PersistQuestion -> Unit
            is ai.teemoon.chat.ReplyEffect.ShowMarker -> lastRow?.let { id ->
                _state.update { s -> s.copy(messages = s.messages.map { if (it.id == id) it.copy(marker = e.marker.rawValue) else it }) } }
            // the rest are driven by the turn's own code, in the order the machine allows them (startGate → the gate
            // after prepareTurn, askUser → hardwareConfirmRequested, sendRequest → the engine, showLastRequestCard → the
            // error card, cancelEngine → the job's cancel, swapSupersededDisplay → ReplySupersession's swap)
            else -> Unit
        }
        // A retry that ended before its request went out, with a reply the user had (0.6.2 "never destroy a reply the
        // user had"): nothing was written, and the chat goes back to how it was. A Think Harder restores on its own.
        if (before != null && replies.live == null && (replies.state == ai.teemoon.chat.ReplyState.RESTORED || replyRows[before]?.writesNothing == true))
            replyRows[before]?.let { ctx -> ctx.heldQuestion = null; ctx.undo?.let { ctx.undo = null; it() } }
        return effects
    }

    /** [at], or one past the reply's question when [at] is not later: a reply sorts after the question it answers. */
    private fun afterQuestion(ctx: ReplyRowContext, at: Long): Long {
        val msgs = _state.value.messages
        val q = ctx.answers ?: pairing(msgs)[ctx.rowId]
        val askedAt = q?.let { id -> msgs.firstOrNull { it.id == id }?.createdAtMs } ?: return at
        return maxOf(at, askedAt + 1)
    }

    /** How the record [mark] names has settled by now, or null: it can while the reply is written (2026-12-25: the reply's end put its old mark back). */
    private fun settledMark(mark: String?): Pair<String, ai.teemoon.chat.SentBeforeConfirmed.Outcome>? {
        val key = mark?.substringAfter('|') ?: return null
        return session?.settledOutcome(key)?.let { said -> ai.teemoon.chat.SentBeforeConfirmed.Outcome.entries.firstOrNull { it.rawValue == said } }?.let { key to it }
    }

    /** [mark] as its record's end has left it by now. */
    private fun markNow(mark: String?): String? = settledMark(mark).let { now -> if (now == null) mark else ai.teemoon.chat.SentBeforeConfirmed.resolved(mark, now.first, now.second) }

    /** After [reply]'s own write: its record may have settled between this row's making and its landing, and the rewrite of the stored marks found the row not there yet. */
    private suspend fun settleStoredMark(r: ai.teemoon.chat.ChatRepository, reply: MessageEntity) {
        settledMark(reply.sentBeforeConfirmed)?.let { (key, outcome) -> r.settleSentBeforeConfirmed(key, outcome) }
    }

    /** persistRow: the generation's row with the status the machine decided. True when Think Harder's transaction saved it. */
    private fun persistRow(g: ai.teemoon.chat.ReplyGeneration, row: ai.teemoon.chat.ReplyRow): Boolean {
        val ctx = replyRows[g] ?: return false
        val keepsText = row.content.isNotEmpty()
        val ended = row.status != ai.teemoon.chat.ReplyStatus.INTERRUPTED
        val reply = MessageEntity(id = ctx.rowId, threadId = ctx.threadId, role = "assistant",
            content = if (keepsText) ctx.text.ifEmpty { row.content } + ctx.held else "",
            // a sealed send's row keeps its gate time: the gate is the record, not the turn's end (review of the pin-refusal round, item 3)
            // never before its own question (#65 lows2, LOW-1): a clock stepped back mid-turn stamped a stopped phone reply before
            // the question it answers, and after a relaunch it sorted outside leaveOut's window and rode the next cloud request
            timestamp = if (ended && !(ctx.gateSaved && ctx.sealed)) afterQuestion(ctx, now()) else ctx.createdAtMs,
            sourcesJson = if (keepsText) ctx.sourcesJson else null, isE2EE = ctx.sealed,
            generatingTimeMs = if (ended) ctx.elapsedMs else null,
            // stopped, or failed, before the request was handed to the engine: it never left either
            status = row.status.rawValue, sentBeforeConfirmed = row.sentBeforeConfirmed.takeUnless { ended && (ctx.neverLeft || !ctx.left) }.let(::markNow))
        val produced = row.status == ai.teemoon.chat.ReplyStatus.COMPLETE || row.status == ai.teemoon.chat.ReplyStatus.CUT_OFF
        _state.update { s -> s.copy(messages = s.messages.map { if (it.id == ctx.rowId) it.copy(text = if (row.status == ai.teemoon.chat.ReplyStatus.DECRYPT_FAILED) "" /* nothing of it is kept, on the screen as on disk */ else if (ctx.held.isNotEmpty() && it.text == ctx.text) reply.content.ifEmpty { it.text } else it.text, status = reply.status, sentBeforeConfirmed = reply.sentBeforeConfirmed ?: it.sentBeforeConfirmed.takeUnless { ended }) else it }) }
        ctx.supersedeSave?.takeIf { produced }?.let { it(reply); return true }
        store(loud = ctx.left) { r, _ -> r.addMessage(reply.id, reply.threadId, reply.role, reply.content, reply.timestamp, sourcesJson = reply.sourcesJson,
            isE2EE = reply.isE2EE, generatingTimeMs = reply.generatingTimeMs, status = reply.status, sentBeforeConfirmed = reply.sentBeforeConfirmed); settleStoredMark(r, reply) }
        return false
    }

    /**
     * The "couldn't save" line's retry (the Fable check of the look-first round, M1): the question goes where it was meant to
     * go — the phone model [ChatUiState.noticeModel], through the phone route — never to the active place. Null when it can;
     * otherwise the short reason the control shows, disabled.
     */
    fun noticeRetryBlocked(): String? {
        val m = _state.value.noticeModel ?: return "nothing to retry"
        if (heldUnreadable) return ai.teemoon.chat.HeldSendMachine.Copy.UNREADABLE
        if (phonePlace(m) == null) return notReady(m)
        return null
    }

    private fun notReady(modelID: String) = "${ai.teemoon.chat.HeldSendMachine.shortName(ai.teemoon.providers.LocalModelCatalog.model(modelID)?.displayName)} isn't ready on this phone"

    /** Sends [text] (the composer's, the question given back) to [ChatUiState.noticeModel] on the phone route. False: nothing sent. */
    fun retryNotice(text: String, images: List<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded> = emptyList()): Boolean {
        if (noticeRetryBlocked() != null || _state.value.isStreaming || deleted()) return false
        val m = _state.value.noticeModel ?: return false
        val phone = phonePlace(m) ?: return false
        return send(text, images = images, route = HeldRoute(m, from = "", answers = emptySet(), place = phone))
    }

    /**
     * A phone-only mark this turn needed could not be saved (the final check of the hardened-tip round, H1; the maintainer's design call,
     * 2026-12-18): the question must not stay in the transcript as sendable history — under the re-saved id no mark covers
     * it, and the next cloud send carried it. Refused before the turn starts (no reply-machine event, so the machine never
     * sits in a refused GATING; M1): the question leaves the transcript and the store, its text goes back to the composer,
     * nothing is kept and nothing sent, and the "couldn't save" line shows with no retry. [replacing]: the retry's turn as it
     * was — its question and replies, which the retry took out of the transcript and the store still holds, go from the
     * store too. A store that can't take them out leaves them as they were, marks untouched (the refused write changed
     * nothing): for this process the held-send state reads unreadable (HeldSendMachine.storeFault); the next launch reads
     * the row phone-only.
     */
    private fun refuseUnmarked(prompt: String, images: List<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded>, replacing: RetriedTurn?,
                               reasking: ChatMessage?, superseded: Set<String>, phoneOnlyReask: Boolean, phoneModel: String?) {
        val now = _state.value.messages.mapTo(HashSet()) { it.id }
        // Think Harder (the Fable check of the composer tip, F3). On a phone-only question (its own mark refused) the question
        // and the replies it would supersede go like the retry family's refusal, the text back to the composer. On another
        // question (a reply mark refused) the exchange the user had stands: nothing of it may leave, and nothing is new to
        // give back. Either way the superseding state clears.
        val reaskOut = reasking != null && phoneOnlyReask
        val gone = (replacing?.messages.orEmpty().map { it.id }.filter { it !in now } +
            (if (reaskOut) listOfNotNull(reasking.id) + superseded else emptyList())).distinct()
        val photos = if (!reaskOut) emptyList() else reasking.images.mapNotNull { ci -> bytesOf(ci)?.let { ai.teemoon.app.imaging.ImageDecodeFrame.Decoded(ci.mime, ci.width, ci.height, it, ci.thumbnail) } }
        if (reasking != null) generation.superseding = ReplySupersession()
        _state.update { s -> s.copy(messages = s.messages.filter { it.id !in gone },
            superseding = if (reasking != null) ReplySupersession() else s.superseding,
            returnedQuestion = if (reasking == null || reaskOut) ReturnedQuestion(prompt, images + photos) else s.returnedQuestion,
            notice = GATE_SAVE_FAILED, noticeModel = phoneModel, error = null, lastError = null) }
        // their marks go only once the delete is durable; a store that keeps them keeps the marks and reads unreadable here
        deleteDurably(gone)
    }

    private fun returnToComposer(g: ai.teemoon.chat.ReplyGeneration) {
        val ctx = replyRows[g] ?: return
        val questionId = ctx.questionId ?: return
        // A decline nobody tapped (the chat left, an ask that came up in a closed chat, the chat deleted) never moves text
        // into the composer (pm, as iOS, 2026-12-18): the question stays in its chat, unsent, with the ordinary "not sent ·
        // retry" — and, never sent, it is never shown sealed. A deleted chat's question goes with the chat: nothing to keep.
        // Only a TAPPED decline returns the question to the composer (the maintainer's call, 2026-12-18): every refusal — busy,
        // a gate or would-go-plain after an ask — keeps it in its chat as an unsent row with retry (review of the pin-refusal round, item 1).
        if (!decliningByTap || untappedDecline || !chatOpen || covered) {
            keptUnsentRow = ctx
            _state.update { s -> s.copy(messages = s.messages.filterNot { it.id == ctx.rowId }.map { if (it.id == questionId) it.copy(isE2EE = false) else it },
                error = if (threadGone) s.error else ai.teemoon.chat.HeldSendMachine.Copy.NOT_SENT) }
            store { r, _ -> r.setSealed(questionId, false) }
            return
        }
        _state.update { s -> s.copy(messages = s.messages.filterNot { it.id == questionId || it.id == ctx.rowId },
            returnedQuestion = ReturnedQuestion(ctx.questionText, ctx.questionImages)) }
        deleteDurably(listOf(questionId))
    }

    /** A record's verdict settled (SentBeforeConfirmed): this chat's replies on it lose or change their mark. */
    fun resolveSentMarks(recordKey: String, outcome: ai.teemoon.chat.SentBeforeConfirmed.Outcome) = _state.update { s ->
        s.copy(messages = s.messages.map { it.copy(sentBeforeConfirmed = ai.teemoon.chat.SentBeforeConfirmed.resolved(it.sentBeforeConfirmed, recordKey, outcome)) })
    }

    /** The chat screen has put the returned question in the composer. */
    fun returnedQuestionTaken() = _state.update { it.copy(returnedQuestion = null) }

    /**
     * How the reply ended, as the kit reads it (G4): finish_reason length or content_filter, or the on-device cap, is cut
     * short; a stream that closed with neither [DONE] nor a finish_reason was cut short too; finish(stop) without [DONE]
     * is complete.
     */
    private fun replyEnd(g: ai.teemoon.chat.ReplyGeneration, last: ai.teemoon.inference.TurnResult?): ai.teemoon.chat.ReplyEvent {
        val reason = when {
            last?.finishReason == "length" || last?.wasTruncated == true -> ai.teemoon.chat.FinishReason.LENGTH
            last?.finishReason == "content_filter" -> ai.teemoon.chat.FinishReason.CONTENT_FILTER
            else -> ai.teemoon.chat.FinishReason.STOP
        }
        if (last != null && last.endedWithoutDone && last.finishReason == null && reason == ai.teemoon.chat.FinishReason.STOP)
            return ai.teemoon.chat.ReplyEvent.StreamEndedWithoutDone(g)
        return ai.teemoon.chat.ReplyEvent.Finish(g, reason)
    }

    /** The turn waiting on the still-checking question, if one is. */
    private var stillChecking: CompletableDeferred<Boolean>? = null

    /** Whether this chat is on screen (ChatScreen sets it); a view model with no screen (tests, previews) counts as open. */
    @Volatile private var chatOpen = true
    /** Moves when the chat is left: what was tapped in an earlier visit sends nothing. */
    private var visit = 0

    /** The chat is on screen again. */
    fun chatOpened() { chatOpen = true }

    /**
     * The chat is left — another chat opened, the list, a deleted chat (F1, the maintainer's call, 2026-12-18, both apps): a
     * still-checking ask lives only while its chat is open, so an open one is DECLINED exactly as cancel does — a fresh
     * question goes back to the composer, a retry keeps its reply, nothing is sent. A turn parked on an ask in a chat that is
     * not open can't exist, so it never blocks another chat's release (rule 4).
     */
    fun chatClosed() {
        chatOpen = false; visit++; OpenAiTransport.endQuietReads()
        if (stillChecking != null) declineUntapped()
    }

    /**
     * Something of the chat's own covers it — a sheet, a dialog, a menu — or the app is not in front (Lifecycle below RESUMED):
     * an ask can't be seen, so it is declined untapped, to the unsent row, never left pending (pm's parity round, iOS 14–16).
     * A refusal landing while covered keeps the row unsent too ([returnToComposer]). ChatScreen reports it.
     */
    fun chatCovered(covered: Boolean) {
        this.covered = covered
        if (covered && stillChecking != null) declineUntapped()
    }
    @Volatile private var covered = false

    /** The chat is deleted, or its delete was tapped and has not landed yet: nothing is sent, held or released here. */
    private fun deleted() = threadGone || isDeleted()

    /** A decline nobody tapped (pm, 2026-12-18): the question stays in its chat as not sent ([returnToComposer]). */
    private var untappedDecline = false
    /** The user's own tap on the ask's "don't send" (or wait, or re-verify): the one decline that returns the question. */
    private var decliningByTap = false
    /** A question kept in its chat as unsent: its reply row is written FAILED instead of deleted (DeleteRows). */
    private var keptUnsentRow: ReplyRowContext? = null
    private fun declineUntapped() { untappedDecline = true; try { answerStillChecking(sendIt = false) } finally { untappedDecline = false } }

    /**
     * The still-checking question's answer, for the turn that is waiting on it: "send anyway" sends THAT reply (the kit's
     * confirm on the same generation, so a pending sent-before-confirmed mark is written); anything else is the decline.
     * [askedKey]: the record and reason the question showed ([askKey]), which change when the checks end under it. The answer is for those
     * alone; null is for what it was raised about.
     */
    fun answerStillChecking(sendIt: Boolean, askedKey: String? = null) {
        answeredKey = askedKey
        if (!sendIt) replies.live?.let { g -> if (replies.state == ai.teemoon.chat.ReplyState.AWAITING_CONFIRM) {
            decliningByTap = !untappedDecline
            try { fire(ai.teemoon.chat.ReplyEvent.Decline(g)) } finally { decliningByTap = false }
        } }
        // The question goes BEFORE the turn is told: on Dispatchers.Main.immediate the turn resumes inside complete(), and for a
        // record that arrived meanwhile it asks again there. Cleared after, that new question was taken off the screen and the
        // turn waited on it for good (1.2.2).
        _state.update { it.copy(hardwareConfirmRequested = false) }
        stillChecking?.complete(sendIt)
    }

    /** What the last answer to the question was for ([answerStillChecking]). */
    private var answeredKey: String? = null
    private var job: Job? = null


    /** Replays a persisted thread into the transcript, each message with its images. */
    fun restore(messages: List<MessageEntity>, attachments: List<ai.teemoon.chat.AttachmentEntity> = emptyList()) {
        // #65 4a: nothing is pruned by a read (the maintainer's design call, 2026-12-19). A store snapshot can lag the
        // transcript, and the transcript can lag the store (a retry not yet committed): absence from either proves nothing.
        // Marks go after their row's delete is durable (deleteDurably), and orphans at the launch sweep (AppState).
        if (_state.value.messages.isNotEmpty() || messages.isEmpty()) { _state.update { it.copy(loaded = true) }; return }
        val byMessage = attachments.groupBy { it.messageId }
        _state.update { s -> s.copy(loaded = true,
            // a reply saved with a provider's raw blocks in it is shown, and sent on, without them; its row is not touched (BraveAnswersFormat)
            messages = messages.map { ChatMessage(it.role, if (it.role == "assistant") ai.teemoon.inference.BraveAnswersFormat.cleanSaved(it.content) else it.content, id = it.id, createdAtMs = it.timestamp, sources = GroundingSource.decodeList(it.sourcesJson), isE2EE = it.isE2EE, generatingTimeMs = it.generatingTimeMs,
                images = byMessage[it.id].orEmpty().sortedBy { a -> a.idx }.map { a -> ChatImage(a.id, a.mime, a.width, a.height, a.path, a.thumbnail) },
                // launch recovery (the kit): the saved status says how the turn ended; a row still "interrupted" reads
                // didn't finish + retry. Nothing is written and nothing is asked again.
                marker = if (it.role == "assistant") ai.teemoon.chat.ReplyStatus.reloadMarker(ai.teemoon.chat.ReplyStatus.fromRaw(it.status))?.rawValue else null,
                sentBeforeConfirmed = it.sentBeforeConfirmed, status = it.status) }) }
    }

    /** A thread's images, as they arrive from the store: each message gets its own, in order. */
    fun applyAttachments(attachments: List<ai.teemoon.chat.AttachmentEntity>) {
        val byMessage = attachments.groupBy { it.messageId }
        _state.update { s -> s.copy(messages = s.messages.map { m ->
            byMessage[m.id]?.let { list -> m.copy(images = list.sortedBy { it.idx }.map { a -> ChatImage(a.id, a.mime, a.width, a.height, a.path, a.thumbnail) }) } ?: m
        }) }
    }

    /** Photos of questions whose store write has not landed (or failed), by [ChatImage.id]: their files don't exist yet. */
    private val photosInHand = HashMap<String, ai.teemoon.app.imaging.ImageDecodeFrame.Decoded>()
    /** ...and, once it landed, the stored image each became: a transcript put back by a restored retry still holds the old one. */
    private val photosLanded = HashMap<String, ChatImage>()

    /**
     * An image's bytes: its file's, or, while it has none, the picked photo in memory. A retry (and the next question's
     * history) read a photo not yet stored through its empty path, found nothing, and sent the text alone (1.2.2).
     */
    private fun bytesOf(ci: ChatImage): ByteArray? =
        if (ci.path.isNotEmpty()) imageBytes(ci) else photosLanded[ci.id]?.let(imageBytes) ?: photosInHand[ci.id]?.image

    /** A question's picked photos as the transcript shows them until they are stored. */
    private fun shownPhotos(questionId: String, images: List<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded>): List<ChatImage> =
        images.mapIndexed { i, d -> ChatImage("$questionId#$i", d.mime, d.width, d.height, "", d.thumbnail).also { photosInHand[it.id] = d } }

    private fun asStored(images: List<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded>) =
        images.map { ChatRepository.NewAttachment(it.mime, it.width, it.height, it.image, it.thumbnail) }

    /** The question's photos are stored as [rows]: the transcript names them, and the picked bytes go. */
    private fun photosStored(questionId: String, shown: List<ChatImage>, rows: List<ai.teemoon.chat.AttachmentEntity>) {
        if (rows.isEmpty() || rows.size != shown.size) return   // a repository that keeps no images: the photos stay in hand
        val stored = rows.map { ChatImage(it.id, it.mime, it.width, it.height, it.path, it.thumbnail) }
        shown.zip(stored).forEach { (was, now) -> photosLanded[was.id] = now; photosInHand.remove(was.id) }
        _state.update { s -> s.copy(messages = s.messages.map { if (it.id == questionId) it.copy(images = stored) else it }) }
    }

    /** An image's bytes, for the viewer. */
    fun imageBytesFor(image: ChatImage): ByteArray? = bytesOf(image)

    /** The composer's send/blind (ComposerSend): the refused alert, the images still in the composer. */
    fun refuseImages() = _state.update { it.copy(imageRefusal = ai.teemoon.app.imaging.CantSeeRoute.REFUSED) }

    /** The screen showed [ChatUiState.imageRefusal]. */
    fun imageRefusalShown() = _state.update { it.copy(imageRefusal = null) }

    /** Whether the current place can take images: the composer's paperclip asks before it opens the picker. */
    fun imagesAllowed(): Boolean = provider()?.let(canSeeImages) == true

    /**
     * The composer's attached photos and their note, held here rather than in the screen: a font-size change rebuilds
     * the activity (it handles rotation and dark mode itself, not font scale), and a plain remember lost them while the
     * text survived (the maintainer's Pixel, 2026-11-12). Compose state, so the composer recomposes on a change.
     */
    val draftImagesState = androidx.compose.runtime.mutableStateOf(listOf<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded>())
    val draftImageNoteState = androidx.compose.runtime.mutableStateOf<String?>(null)
    var draftImages: List<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded>
        get() = draftImagesState.value
        set(v) { draftImagesState.value = v }
    var draftImageNote: String?
        get() = draftImageNoteState.value
        set(v) { draftImageNoteState.value = v }
    /** Photos chosen but not yet read and decoded: a placeholder tile each, and send waits (ComposerImages.canSend). */
    val draftPendingState = androidx.compose.runtime.mutableStateOf(0)
    val draftPending: Int get() = draftPendingState.value
    /** [n] photos are on their way (the picker returned them, a paste or a share brought them, the camera took one). */
    fun pendingStarted(n: Int) { if (n > 0) draftPendingState.value += n }
    /** [n] pending photos have been read: the ones that decoded join the draft and the tiles go, in ONE write. */
    fun pendingLanded(n: Int, frames: List<ai.teemoon.app.imaging.ImageDecodeFrame>, limit: Int, note: String? = null) {
        // one snapshot: the strip never draws a frame with neither the tile nor its photo
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
            val added = ai.teemoon.app.imaging.ComposerImages.add(draftImages, frames, limit)
            draftImagesState.value = added.kept
            (note ?: added.note)?.let { draftImageNoteState.value = it }
            draftPendingState.value = (draftPending - n).coerceAtLeast(0)
        }
    }
    /** [n] pending photos will never land (the read was cancelled): their tiles go. */
    fun pendingDropped(n: Int) { draftPendingState.value = (draftPending - n).coerceAtLeast(0) }

    /**
     * Before the "can't see images" alert (iOS; the maintainer 2026-11-12): a home Ollama model whose ability
     * is unknown or stale has its machine asked about that one model; true when it reads images (and that is kept).
     */
    suspend fun recheckImages(): Boolean = provider()?.let { recheckHomeImages(it) } == true

    // What a tap chose, read at the tap and again when its wait ends (SendTap): the screen's delayed sends compare the two.
    private fun tapPlace(): TapPlace? = provider()?.let { TapPlace.of(it, keyRevision(it)) }
    /** The composer's send. */
    fun draftTap(prompt: String, images: List<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded>) = SendTap(tapPlace(), GatedSend(prompt, images))
    /** A retry or Think Harder of [question]; the chat's last by default, which is what the error card's retry asks. */
    fun questionTap(question: ChatMessage? = retryTarget(), thinkHarder: Boolean = false) = SendTap(tapPlace(), TapQuestion(question?.id, thinkHarder))

    /** [read] on the main thread, for a connection's thread that waits for it; [otherwise] when the main thread doesn't answer in ten seconds. */
    private fun askedOnMain(otherwise: String, read: () -> String?): String? = kotlinx.coroutines.runBlocking {
        val said = kotlinx.coroutines.withTimeoutOrNull(10_000) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) { listOf(read()) } }
        if (said == null) otherwise else said.single()
    }

    /** [place] is still at the address and has the key ([key], its revision) a turn was tapped with. */
    private fun addressStillHolds(place: Provider, key: Int): Boolean = keyRevision(place) == key && addressStands(place)

    /** The place a send was tapped for, and which key it had then. */
    class TappedPlace(val place: Provider, val key: Int)

    /** A send waits for a stopped turn to wind down ([send]'s stop window). It is the chat's one next turn: nothing else starts. */
    private var sendWaiting: Boolean
        get() = _state.value.isSendWaiting
        set(value) = _state.update { it.copy(isSendWaiting = value) }

    /**
     * A send that waited out a stopped turn and can't go: nothing was sent. The question goes back to the composer, whose send
     * it was, merged with one already on its way there; a retry's turn comes back as it was, and says it was not sent.
     */
    private fun giveBack(prompt: String, images: List<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded>, retry: Boolean, replacing: RetriedTurn?) {
        // Also for a chat whose delete was tapped meanwhile (1.2.2 review): a delete that fails brings the chat back
        // ([threadRestored]), and what was typed for it with it. A chat that does go takes this with it.
        if (retry) { replacing?.let(::putBack); if (!deleted()) _state.update { it.copy(error = ai.teemoon.chat.HeldSendMachine.Copy.NOT_SENT) }; return }
        _state.update { s -> s.copy(returnedQuestion = s.returnedQuestion?.let { ReturnedQuestion(it.text + "\n\n" + prompt, it.images + images) } ?: ReturnedQuestion(prompt, images)) }
    }

    /** A retry that did not start: the transcript as it was before it. */
    private fun putBack(was: RetriedTurn) {
        generation.offerByMessageID.putAll(was.offers)
        _state.update { it.copy(messages = was.messages, offers = generation.offerByMessageID.toMap()) }
    }

    /**
     * [acceptedDegrade] is the user having chosen "send anyway" on the soft alert, which a CONFIRM after
     * prepareTurn settles may honour; a BLOCK never is (iOS ChatViewModel.generate, 9f4aa84).
     */
    /**
     * [effort]: chat sends low unless the person asks for more (iOS, the maintainer 2026-10-19); null is the provider's own
     * default. [askedAtMs]: the question's time, kept by a plain retry (iOS restampIfReasked); null is now — a new
     * question, or Think Harder asking again. [reasking]: Think Harder's question, already in the transcript and the
     * store, asked again in place of [superseded] — the replies that stay, dimmed, until the new one lands.
     *
     * True: the message was taken, now or once a stopped turn has wound down, and the composer may clear. False: nothing was
     * sent and nothing changed; whoever called still holds it. The composer cleared whatever the answer until 1.2.2, and a
     * message refused here was in no chat, no store and no composer.
     */
    fun send(prompt: String, acceptedDegrade: Boolean = false, downgradeAskShown: Boolean = false, effort: ReasoningEffort? = ReasoningEffort.CHAT_DEFAULT, askedAtMs: Long? = null,
             reasking: ChatMessage? = null, superseded: Set<String> = emptySet(), retried: Boolean = false,
             /** Picked images, already decoded and re-encoded in the isolated process (IMAGES.md §4). */
             images: List<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded> = emptyList(),
             /**
              * The stored rows a retry (or a moved release, F5) takes out: deleted BY ID, in the same ordered write that saves the
              * question again. Never by time — a delete "from this time on" took a held question stamped after a clock step
              * back with it (the Fable check of the durable-delete tip, M-A); the time-range form is gone (#65 lows, 2026-12-19).
              */
             clearStoredIds: List<String> = emptyList(),
             /** A retry's turn as it was: what the chat goes back to if the retry ends before its request goes out. */
             replacing: RetriedTurn? = null,
             /** The record the "send anyway" ask showed ([askKey] when it appeared): [acceptedDegrade] answers that record only. */
             askedKey: String? = null,
             /** A retry's question as stored: sealed stays sealed, whatever the retry sends (a retry never downgrades the flag). */
             keptSealed: Boolean = false,
             /** What the retried question says of how it was sent, as [keptSealed]. */ keptMark: String? = null,
             /** The phone route a deferred send carries (the stop window below); null reads it from [heldRoute]. */
             route: HeldRoute? = null,
             /** The place and key at the tap, for a send that waited in the stop window; null: this call is the tap. */
             tapped: TappedPlace? = null): Boolean {
        // #65 4a: the phone route this send was started with — a release, or a phone-only question's own retry — read FIRST,
        // before anything can return or defer. The stop window below used to defer the send and return, and the caller's
        // finally (retry, retryHeld) cleared the route before the deferred send read it: "retry on gemma" in the stop window
        // went to the ACTIVE place, the cloud included, with tools, and the question lost its phone-only mark (send-path
        // review of the not-sent round, item 1). The deferred send carries it as a parameter instead.
        val held = route ?: heldRoute.also { heldRoute = null }
        // "send anyway" on the composer's ask was a tap on THIS chat: nothing covers it now, so an ask in this frame is not
        // declined as unseen (final lows, L4)
        if (acceptedDegrade) covered = false
        // One send waits for a stopped turn at most: a second stays where it is, in the composer. Both used to wait, the first
        // began its turn, and the second returned at isStreaming with its composer already cleared.
        if ((prompt.isBlank() && images.isEmpty()) || _state.value.isAnswering || sendWaiting) return false
        // a chat whose delete was tapped (landed or not) sends nothing (pm's parity round, 2026-12-18)
        if (deleted()) return false
        // No place, no turn. This is the last gate, not the first — the composer's SendPrep stops a send with no place
        // (BLOCKED_NO_PROVIDER) — but the error card's retries call send() directly. There used to be a compiled
        // default endpoint (the emulator's fake server, in clear) for them to fall back to; flagged by the local audit.
        // #65 4a rule 1: a held release goes to the held phone model only, checked HERE, where the turn reads its provider
        // (the reply row's place is this one). A place that moved since the release — a cloud model, a computer, near.ai —
        // sends nothing: the turn the retry dropped comes back and the hold waits for its model again.
        val releasing = held?.modelID
        val releasedFrom = held?.from
        // a phone-only question's own retry goes to its phone model, not the active place (retry)
        // The place is the TAP's (1.2.2): a send that waited in the stop window read it after the wait, so a question tapped
        // for one place went to the place picked meanwhile.
        val at = tapped ?: (held?.place ?: provider())?.let { TappedPlace(it, keyRevision(it)) }
        val place = at?.place
        if (releasing != null && (place?.localModelID != releasing || (held.place == null && provider()?.localModelID != releasing))) {
            replacing?.let(::putBack)
            threadId?.let { heldSends?.unrelease(it) }
            return false
        }
        place ?: return false
        // No model, no turn. The composer's SendPrep asks too; this is for a model that went while the gate's question was up, and
        // for the error card's retries (iOS mustRefuseMissingModel, 2026-12-26). The message stays with whoever called.
        if (place.model.isBlank()) { replacing?.let(::putBack); _state.update { it.copy(needsModel = true) }; return false }
        // After the wait: another key than the tap's, or an attested place that is no longer the one selected (its session, and so
        // its gate, are the new place's), sends nothing ([giveBack]). Any other place keeps its question, whatever is selected now.
        // A place deleted or edited meanwhile (a form saved under the wait) is not the one tapped for either, selected or not.
        if (tapped != null && (keyRevision(place) != tapped.key || !placeStands(place) ||
                (ProviderCapability.ATTESTATION in place.capabilities && provider()?.let { TapPlace.of(it) } != TapPlace.of(place)))) return false
        // UNREADABLE (pm, matching iOS round 10, 2026-12-18): a re-ask of a stored question — a retry, Think Harder — never
        // starts while the held-send key can't be read: that question may be one that must not leave. No control offers one
        // (retryTarget, canThinkHarder, retryQuestion); this is the last gate. The turn as it was comes back.
        if (heldUnreadable && (retried || reasking != null)) {
            replacing?.let(::putBack)
            return false
        }
        // IMAGES.md §4: images go only to a model whose catalogue says it takes them. A refused send sends nothing.
        val vision = canSeeImages(place)
        if (images.isNotEmpty() && !vision) { _state.update { it.copy(imageRefusal = ai.teemoon.app.imaging.CantSeeRoute.REFUSED) }; return false }
        // The stop window (pm sweep 2026-11-06, A2): stop() settles the screen at once, but the stopped turn's job runs
        // until its read returns, and the engine takes one turn at a time. A send here passed the check above, the
        // composer cleared, and the turn refused to begin — the message was lost. It waits for the stopped turn, for the
        // place it was tapped for ([at]), and one that can't go then is given back. The same for a turn whose answer is finished ([ChatUiState.isReplyFinished]).
        job?.takeIf { (it.isCancelled || _state.value.isStreaming) && !it.isCompleted }?.let { stopping ->
            sendWaiting = true
            viewModelScope.launch {
                try { stopping.join() } finally { sendWaiting = false }
                if (!send(prompt, acceptedDegrade, downgradeAskShown, effort, askedAtMs, reasking, superseded, retried, images, clearStoredIds, replacing, askedKey, keptSealed, keptMark, held, at))
                    giveBack(prompt, images, retry = retried || reasking != null, replacing)
            }
            return true
        }
        // The attestation session is the ACTIVE place's (near.ai's). A turn to any other place — a phone-only question's own
        // "retry on gemma" while near.ai is active — must not read its gate, write its bookkeeping (abandon, finish) or take
        // its canSeal for the question's sealed flag (Fable review of the stopping-turn round, F2): the session is this turn's only when the
        // turn's place is the place it attests.
        @Suppress("NAME_SHADOWING") val session = this.session?.takeIf { it.ownsTurn(place) }
        // Whether this turn started attestable (an attested or unknown near.ai tier): such a turn never leaves unsealed.
        val startedAttestable = ProviderCapability.ATTESTATION in place.capabilities
        // "send anyway" to a soft state: remembered for this record and reason, so it isn't asked again (near-send-gate-rule)
        // 1.1.1 audit B8: the answer covers the record the ask showed ([askedKey]), never one that arrived since — a
        // refetch between the ask and the tap leaves this record unanswered, so the gate below asks again.
        // 1.1.1 audit cut review item 1: the tier-downgrade ask's own answer (downgradeAskShown) is consent per model, not
        // per record. Audit line/112: so it may ONLY accept the model (acceptPlainModel), never reach rememberConfirmation.
        // That path writes the (record, reason) memory; while the tier is plain the key's reason half is empty ("record|"),
        // which matches no attested key only by luck — one refactor from a silent "send anyway" on a soft degrade.
        if (acceptedDegrade) { session?.let { val keyMatches = askedKey != null && askKey() == askedKey
            if (downgradeAskShown && it.sealedModelWentPlain) it.acceptPlainModel()
            else if (keyMatches) it.rememberConfirmation(pending = _state.value.hardwareConfirmRequested || it.sendPending, downgradeAskShown = downgradeAskShown) }; _state.update { it.copy(hardwareConfirmRequested = false) } }
        // A new message instead of an answer to the "still checking" question: that question is declined (the kit's
        // decline), so the chat is free for this one. "send anyway" comes back as a retry and replaces it instead.
        if (!retried && reasking == null && replies.state == ai.teemoon.chat.ReplyState.AWAITING_CONFIRM) replies.live?.let { fire(ai.teemoon.chat.ReplyEvent.Decline(it)) }
        // never before the chat's newest message (as hold's): a wall clock that steps back never stamps a turn before a held
        // question (the Fable check of the durable-delete tip, M-A)
        val startMs = monotonicNow()
        if (!generation.beginTurn(startMs)) return false
        OpenAiTransport.endQuietReads()
        // #65 4a rule 2: any turn in the chat ends its hold. A fresh question answers the held ones (its context); the user's
        // own retry of the held question — the error card, search-off, Think Harder — asks it. Either way it must not go
        // out again when the phone model lands. Only the release's own turn leaves the machine alone (it took the hold).
        // Rule 1 strict (the maintainer's call, 2026-12-18): read before the turn ends the hold. A held question waits for its
        // phone model only; a turn to any other phone model carries none of it in its history.
        // And the PHONE-ONLY set (security review of the phone-only round, F2): a question held for the phone stays on the phone until a
        // phone turn answers it. The hold above is gone once any turn starts (rule 2), and a stopped or gated hold was never
        // read here, so a retry, a re-verify-and-send or the next send carried it to the cloud as history. The set outlives
        // the hold and is read whatever its state: no wire to a place that is not the phone carries those ids.
        val phoneTurn = place.localModelID != null
        val phoneOnly = phoneOnlyIds()
        // F5: a chat may hold for two phone models — even a release leaves out the questions another model's hold waits on.
        val heldElsewhere = threadId?.let { heldSends?.holds(it) }.orEmpty().filter { it.modelID != place.localModelID }
            .flatMapTo(HashSet()) { it.messageIDs } + (if (phoneTurn) emptySet() else phoneOnly)
        // Rule 2 as iOS has it (the maintainer's call, 2026-12-18): a turn no longer ends the chat's holds as it starts. Only
        // a turn that COMPLETES ends the holds for the model it ran on (below); a cloud turn, or one on another phone
        // model, leaves the other holds waiting.
        // The old reply stays until the new one lands (ReplySupersession); the model is never sent it, nor the
        // question a second time.
        if (reasking != null) setSuperseding(ReplySupersession(superseded))
        val prior = generation.superseding.history(_state.value.messages).let { m -> if (reasking != null) m.takeWhile { it.id != reasking.id } else m }
        // "cache — first message" is a chat's first SEND only. Asking the first question again — a retry, Think Harder —
        // reads its figure, "cache 0%" on a miss (the maintainer, 2026-10-21, cache-first-message-retry).
        generation.turnIsFirstMessage = reasking == null && !retried && prior.none { it.role == "user" }
        // the ids' stamp is the start time, unless a send already took that millisecond (MessageIds.stamp: two rows never share an id)
        // A question's id is its millisecond: one already in the chat (a held question saved this millisecond, whose time
        // HeldSend pushed past now) would be overwritten by this one's write — the next free millisecond is taken instead.
        // Both ids, for every turn (#65 lows3): a Think Harder re-ask writes only its reply a-<s>, and skipped the loop — a stamp
        // that ran ahead onto a held question's millisecond wrote a-<s> beside that m-<s>, and the pair by id
        // (MessageIds.questionOfReply) read the cloud's reply as the held question's answer.
        // (a reply's stamp is read off its id, a Think Harder reply's "a-<s>-r…" too: MessageIds.stampOfReply)
        val free = { s: Long -> _state.value.messages.none { it.id == ai.teemoon.chat.MessageIds.question(s) || ai.teemoon.chat.MessageIds.stampOfReply(it.id) == s } }
        var idStamp = ai.teemoon.chat.MessageIds.stamp(startMs)
        while (!free(idStamp)) idStamp = ai.teemoon.chat.MessageIds.stamp(idStamp + 1)
        val userMessageId = reasking?.id ?: ai.teemoon.chat.MessageIds.question(idStamp)
        val askedAt = askedAtMs ?: startMs
        // a Think Harder reply names the question it re-asked in its id (#65 lows4): a stored one pairs by id after a relaunch
        val assistantId = reasking?.let { ai.teemoon.chat.MessageIds.reaskReply(idStamp, it.id) } ?: ai.teemoon.chat.MessageIds.reply(idStamp)
        val tid = threadId ?: ""
        // The release re-saves the held question under this id (a retry): the new row is phone-only too, until answered.
        // F2 (security check of the write-ahead round): a mark that can't be written sends nothing — refused before the turn starts (below)
        var marksSaved = releasing == null || heldSends?.markPhoneOnly(tid, userMessageId, releasing, from = releasedFrom) != false
        // What a phone turn that COMPLETES answers (the maintainer's call, 2026-12-18): its own question — as held and as
        // re-saved — and, for a release, every question of the released hold, which the phone had as its context (the
        // maintainer's call, 2026-12-18); never other phone-only questions in its history, which it did not answer.
        val phoneAnswers = if (!phoneTurn) emptySet() else (listOfNotNull(userMessageId, releasedFrom) + held?.answers.orEmpty())
            .filterTo(HashSet()) { it in phoneOnly || (releasing != null && it == userMessageId) }
        // A phone turn whose history holds a phone-only question it is not answering runs with no tools either.
        // Kept (the maintainer's call, 2026-12-18): it ends when that question is answered on the phone (a completed phone turn
        // asking it: the release, or the user's retry, which goes there), or deleted.
        // The history this request SENDS, after the cap trims it from the start (buildWireMessages keeps the newest
        // maxMessages − 1): what "carried" means is what went on the wire, never a question trimmed out of a long chat
        // (the maintainer's call, 2026-12-18, as iOS).
        // (only the rows the wire keeps, by its own rule — ChatGeneration.goesOnWire — before the same cap)
        val sentPrior = (if (heldUnreadable) emptyList() else leaveOut(prior, heldElsewhere)).filter { it.toolCall == null && ChatGeneration.goesOnWire(it.role) && !(it.role == "assistant" && it.text.isBlank()) }
        val sentIds = (place.effectiveMaxMessages?.let { sentPrior.takeLast(maxOf(0, it - 1)) } ?: sentPrior).mapTo(HashSet()) { it.id }
        val carried = if (!phoneTurn) emptySet() else prior.filter { it.role == "user" && it.id in phoneOnly && it.id in sentIds && it.id !in phoneAnswers }.mapTo(HashSet()) { it.id }
        val phoneOnlyContext = phoneTurn && prior.any { it.id in phoneOnly && it.id in sentIds }
        // Own-turn keeps the mark (the maintainer's call, 2026-12-18, the formal model's HsEnd): the held questions of THIS
        // model the request sends — a completed turn ends their hold (turnCompleted) but answers none of them, so they stay
        // phone-only and read "kept on this phone", with no "not sent" and no retry.
        // (a release taken and not yet asked counts too: the hold it took is its questions')
        val carriedHeld = if (!phoneTurn) emptySet() else (heldSends?.all.orEmpty().filter { it.threadID == tid && it.modelID == place.localModelID }
            .flatMap { it.messageIDs } + heldReleased?.takeIf { it.modelID == place.localModelID }?.messageIDs.orEmpty()).filterTo(HashSet()) { it in sentIds }
        // Item 2 (the maintainer's call, 2026-12-18, as iOS has it): this turn's reply rides on those unanswered questions —
        // it is phone-only too, and clears with them (HeldSendMachine.markPhoneOnlyReply).
        if (marksSaved && carried.isNotEmpty()) marksSaved = heldSends?.markPhoneOnlyReply(tid, assistantId, carried) != false
        if (!marksSaved) { generation.endTurn(); refuseUnmarked(prompt, images, replacing, reasking, superseded, phoneOnlyReask = releasing != null,
            phoneModel = releasing ?: place.localModelID); return true }   // taken, and handed back by the refusal itself

        // The wire transcript: system prompt (unless the provider forbids one), then the prior turns capped from the end.
        // Every user turn carries the time IT was sent, from its stored timestamp (iOS): the same turn
        // spells the same bytes on every request, so a cached prefix and a kept on-device conversation hold.
        val timeNotes = ChatGeneration.wantsTimeNotes(systemPrompt(), omitSystemPrompt = place.effectiveOmitSystemPrompt)
        // What this request may say about the person, decided beside the place it goes to (docs/DISCLOSURE.md, iOS
        // 868edec6). Sealed is the place's end-to-end promise, not the live seal iOS reads: this transcript is built
        // before the turn's TEE context, and an attestable turn never leaves unsealed (startedAttestable above).
        val disclosure = ai.teemoon.providers.DisclosurePolicy.of(ai.teemoon.providers.WhereLocality.of(place), sealed = place.claimsEndToEndEncryption)
        fun noted(text: String, atMs: Long) = if (timeNotes) text + ChatGeneration.timeNote(atMs, disclosure) else text
        fun wired(m: ChatMessage) = m.images.mapNotNull { ci -> bytesOf(ci)?.let { ai.teemoon.inference.WireImage(ci.mime, it) } }
        // an empty reply row (a turn that failed, or was stopped before its first word) never goes on the wire
        // A question left out takes its own replies with it, up to the next question (send-path review of the not-sent round, item 2): a
        // cut-off phone reply to a phone-only question rode the cloud's history as an orphan assistant turn.
        // UNREADABLE: every request — cloud, home server or phone — carries only the question asked now, created in this
        // launch (no history, no assistant row): nothing it could hold is known, so nothing of it may ride a request, and a
        // phone reply never reads a held question unmarked (pm, matching iOS round 10, 2026-12-18).
        val all = sentPrior.map { WireMessage(it.role, if (it.role == "user") noted(it.text, it.createdAtMs) else it.text, wired(it)) } +
            WireMessage("user", prompt)
        // The question's images: picked now, or — Think Harder asking again — the ones it already carries.
        val askedImages = images.map { ai.teemoon.inference.WireImage(it.mime, it.image) } + (reasking?.let(::wired) ?: emptyList())
        // IMAGES.md §4: the newest 10 images / 8 MiB travel (on the phone: up to 10, the question's then earlier ones, §4b (iOS v1.3.0)); older ones, or all of them to a model that cannot see images,
        // become a fixed line for this request only.
        val wire = ChatGeneration.buildWireMessages(all, ChatGeneration.resolvePromptTemplates(systemPrompt(), disclosure = disclosure),
            maxMessages = place.effectiveMaxMessages, omitSystemPrompt = place.effectiveOmitSystemPrompt)
        val capped = if (place.isLocal && vision) ai.teemoon.app.imaging.ImageHistory.applyOnDevice(wire, askedImages, prepare = ai.teemoon.app.imaging.OnDeviceImage::prepare)
            else ai.teemoon.app.imaging.ImageHistory.apply(wire, askedImages, vision)
        val history = capped.history
        val promptImages = capped.promptImages
        val leftOutNote = capped.leftOut.takeIf { it > 0 }?.let { n ->
            if (vision) ai.teemoon.app.imaging.ImageCopy.leftOutForSize(n) else ai.teemoon.app.imaging.ImageCopy.leftOutCantSee(n) }
        // The question's sealed flag is what its send carried (iOS; audit 1.2.0 whole review, 2026-12-09): the incident exposure
        // filter matches sealed rows by their stored time (IncidentExposure), and canSeal at the tap under-marked (a record that landed
        // after the tap) and over-marked (a send that went out plain). This tap-time value is provisional, kept only if the turn never
        // ends (a kill mid-turn: sealed when it could have been, the conservative side); settleQuestionSeal writes the sent value at the
        // turn's end. A retry starts from the retried question's flag, and Think Harder writes no question row here.
        val questionSealedBase = reasking?.isE2EE ?: keptSealed
        /** What the question said of an earlier send, put back when this one never leaves. */
        val questionMarkBase = if (reasking != null) reasking.sentBeforeConfirmed else keptMark
        // Created UNMARKED (pm's parity round, iOS 14–16, 2026-12-18): canSeal at the tap marked a question that was then only
        // asked (a kill while asked read sealed). It is marked sealed as its request leaves sealed ([markSealedAtGate]),
        // so a kill mid-stream reads sealed and a kill while asked reads unsealed.
        val questionSealed = questionSealedBase
        val shownImages = shownPhotos(userMessageId, images)

        _state.update { it.copy(
            messages = it.messages +
                listOfNotNull(ChatMessage("user", prompt, id = userMessageId, createdAtMs = askedAt, images = shownImages, isE2EE = questionSealed, sentBeforeConfirmed = questionMarkBase).takeIf { reasking == null }) +
                ChatMessage("assistant", "", streaming = true, id = assistantId, createdAtMs = startMs + 1),
            error = null, lastError = null, notice = null, noticeModel = null, isStreaming = true, isReplyFinished = false,
            thinkHarderLevel = if (effort == ReasoningEffort.THINK_HARDER) ReasoningEffort.sentValue(ReasoningEffort.For(effort, place).bodyFields()) else null,
            // in the tap's own frame, or the placeholder reads thinking before the gate's wait shows
            waitingForVerification = ProviderCapability.ATTESTATION in place.capabilities,
            sources = emptyList(), isExecutingTools = false, awaitingModel = false, waitingOn = place.name.takeUnless { place.isLocal }, providerBusy = false, turnStartedAtMs = startMs, turnOnDevice = place.isLocal,
            imagesLeftOut = leftOutNote,
        ) }

        val endpoint = place.chatCompletionsUrl
        val model = place.model
        val providerName = place.name
        val waitName = providerName.takeUnless { place.isLocal }

        // The reply's generation (the kit's newGeneration); its row is started after the question's own write, so a retry's delete
        // never takes the new row: a plain turn writes its row "interrupted" now, Think Harder writes nothing yet.
        val g = nextGeneration()
        val ctx = ReplyRowContext(assistantId, tid, startMs + 1).also { replyRows[g] = it }

        // A retry's delete, then the question again, in that order — and only when the machine commits the retry (its
        // request goes out, or it ends with no reply to restore): until then the store keeps the turn the user had.
        // Its outcome is the turn's to wait for (ReplyRowContext.questionWrite): no request leaves before its question is stored.
        val writeQuestion = { if (clearStoredIds.isNotEmpty()) rowsOwed[userMessageId] = clearStoredIds; ctx.questionWrite = storeTold { r, t ->
            // One transaction (send-path review of the not-sent round, item 3): the store's observers never see the chat with the
            // old turn deleted and the question not yet saved again — a snapshot from between them pruned the
            // re-saved question's phone-only mark (restore's dropGone). Its photos are in it too: never a question without them.
            val stored = r.replaceQuestion(clearStoredIds, MessageEntity(id = userMessageId, threadId = t, role = "user", content = prompt, timestamp = askedAt, isE2EE = questionSealed, sentBeforeConfirmed = questionMarkBase), asStored(images))
            rowsOwed.remove(userMessageId)
            // the retry's old rows are gone for good, durably: a hold of the re-saved question follows it to its new row, and
            // the old rows' marks go now (the new id's mark is already on)
            if (releasedFrom != null && releasedFrom in stored.dropped) heldSends?.carryHolds(t, releasedFrom, userMessageId)
            heldSends?.forgetRows(t, stored.dropped.toSet())
            // No title is stored at send (as iOS; 1.2.0, the maintainer 2026-11-30): the list and the header derive
            // "image" / the first user text at display (ThreadListTitle). This used to write the first line here, and a stored title
            // with no source reads as imported to the generated-title rules (ChatTitleWrite.effectiveSource), so no new chat
            // could ever be titled. A chat's title is stored only by a rename, an import or a generated title.
            photosStored(userMessageId, shownImages, stored.photos)
        } }
        if (reasking == null && !retried) writeQuestion()

        if (reasking == null) { ctx.questionId = userMessageId; ctx.questionText = prompt; ctx.questionImages = images }
        else ctx.reaskedQuestionId = reasking.id
        if (reasking == null && retried) ctx.heldQuestion = writeQuestion
        if (reasking != null || retried) ctx.retryEffort = effort ?: ReasoningEffort.CHAT_DEFAULT
        replacing?.let { was -> ctx.undo = { putBack(was) } }
        /** The gate save ran (a sealed send), and whether its marks were taken back (provably nothing sent). */
        var gateRowSaved = false
        /** ...or was asked for: it may have landed though the turn was stopped as it waited. */
        var gateSaveAsked = false
        var gateRowTakenBack = false
        /** Think Harder's new reply replaced the old one (its row is the reply now). */
        var thinkHarderReplaced = false
        val replyPlace = if (place.isLocal) ai.teemoon.chat.ReplyPlace.LOCAL else ai.teemoon.chat.ReplyPlace.REMOTE
        if (reasking != null) ctx.supersedeSave = { reply ->
            when (val outcome = generation.superseding.outcome(failed = false, cancelled = false, output = reply.content)) {
                ReplySupersession.Outcome.Restore -> Unit
                is ReplySupersession.Outcome.Replace -> {
                    thinkHarderReplaced = true
                    val restamped = restampIfReasked(reasking, ReasoningEffort.THINK_HARDER, askedAt)
                    val question = MessageEntity(id = userMessageId, threadId = tid, role = "user", content = prompt, timestamp = restamped, isE2EE = reasking.isE2EE || ctx.sentSealed == true)
                    land(outcome.replyIDs, userMessageId, restamped)
                    // a sealed Think Harder's reply keeps its gate time: the gate is the record, not the turn's end (iOS round 18)
                    val dated = if (gateRowSaved && ctx.sealed) reply.copy(timestamp = ctx.createdAtMs) else reply
                    store { r, t -> r.supersede(outcome.replyIDs.toList(), question, restamped, dated); settleStoredMark(r, dated); heldSends?.forgetRows(t, outcome.replyIDs.toSet()) }
                }
                null -> store { r, _ -> r.addMessage(reply.id, reply.threadId, reply.role, reply.content, reply.timestamp, sourcesJson = reply.sourcesJson,
                    isE2EE = reply.isE2EE, generatingTimeMs = reply.generatingTimeMs, status = reply.status, sentBeforeConfirmed = reply.sentBeforeConfirmed); settleStoredMark(r, reply) }
            }
        }
        fire(when {
            reasking != null -> ai.teemoon.chat.ReplyEvent.ThinkHarder(g, replyPlace, superseded.map(::generationOfRow))
            retried -> ai.teemoon.chat.ReplyEvent.Retry(g, replyPlace, (replyRows.filter { (k, v) -> k != g && v.rowId in clearStoredIds }.keys
                + listOfNotNull(replies.live) + replacing?.replyIds.orEmpty().map(::generationOfRow)).distinct(),
                restorable = replacing?.restorable == true)
            else -> ai.teemoon.chat.ReplyEvent.Send(g, replyPlace, images = images.size)
        })

        val tools = generation.makeGroundingTools(place, groundingKey(), tid, localContextTokens(place), today = disclosure.toolDay(java.time.Instant.now()),
            searchTurnedOff = searchKeyTurnedOff(), heldRelease = releasing != null || phoneAnswers.isNotEmpty() || phoneOnlyContext || heldUnreadable)

        // Opened per turn below: the transport is built after prepareTurn so it carries this turn's context.
        var lastResult: RequestResult? = null
        var persisted = false
        /** This turn's requests handed to the transport (CountingTransport). */
        var requestsSent = 0
        // A title never asks: only a turn that went out with nothing asked or pending clears one (iOS titleSendClear, 06156a14).
        var titleSendClear = false
        // This turn's job: once stopped, its stream writes nothing. A transport whose read outlives the stop (a
        // blocked read, an on-device engine finishing its step) used to write into whatever row was then last — after
        // a stopped Think Harder, the restored old reply; after a stop before any text, the question's own bubble.
        var turnJob: Job? = null
        fun stopped() = turnJob?.isCancelled == true
        // The reply's one save. Under Think Harder it is iOS's `.replace`: the old reply deleted, the question
        // restamped and the new reply saved in one transaction, and the transcript swapped in the same update; a
        // blank reply is `.restore` — nothing saved, and the turn's end puts the old one back.
        // What the reply's row is written from: the machine decides when and with which status (persistRow, above).
        fun persistReply(text: String, sources: List<GroundingSource>, sealed: Boolean, elapsed: Long?) {
            ctx.text = text; ctx.held = ""; ctx.sourcesJson = sources.takeIf { it.isNotEmpty() }?.let(GroundingSource::encodeList); ctx.sealed = ctx.sealed || sealed; ctx.elapsedMs = elapsed
        }
        /** The gate was passed with the user's "send anyway" about this very record's age (N1). */
        var ageAnswered = false
        /**
         * BETWEEN THE ROUNDS OF ONE TURN (the maintainer's call, 2026-12-22; iOS port pending (1.2.2)): after a web search or another
         * tool, the follow-up request reads the gate again. A HARD failure of near.ai's checks since the turn began stops the turn:
         * no further request leaves, the text so far stays, and the hard block's own message shows (the ask's, [E2EEAsk.make]).
         * A pending or a soft state does not stop a turn that is already running, and the place stays the turn's own: a session that
         * is another place's by now says nothing about this one.
         *
         * Three more states stop it (docs/SDK_ADOPTION.md section 4; iOS port pending (1.2.2)), each for [turn], the context the turn's
         * last request was sealed with: near.ai rejected the key, or a send refused the record's gateway pin (N3); the record passed its
         * age since the gate was passed (N1; an age the user answered at the ask does not count, [ageAnswered]); the session holds
         * another record than the turn's (N2: [nextRound] may move the turn to it first; never sealed to the old one).
         * Null: the next request may go. No text here says "nothing was sent": an earlier request of the turn was.
         */
        fun roundGate(turn: TeeContext?): String? {
            // the place deleted, moved to another address or given another key since the tap: what was read then is no longer the person's to use
            if (!addressStillHolds(place, at.key)) return ReplyMarkerCopy.CUT_SHORT
            val s = session?.takeIf { it.ownsTurn(place) }
                // another place's session says nothing about this turn's checks; its own record's hour still counts (security review, 2026-12-23)
                ?: return if (turn != null && !ageAnswered && session?.recordExpired(turn.attestation) == true) ROUND_STOPPED else null
            if (s.degradeIsHardFailure)
                return E2EEAsk.make(hardFailure = true, pendingAsk = null, softButSealed = false, cause = s.e2eeDegradedReason, framing = s.blockFraming).message
            if (turn == null) return null
            if (s.keyRejectedAsks) return ai.teemoon.confidential.TrustScopeText.KeyRejected.REASON
            if (s.heldRecordPinRefused || (s.heldRecordExpired && !ageAnswered) || s.attestation !== turn.attestation) return ROUND_STOPPED
            return null
        }
        /** The watch that leaves word for the transport's IO thread (below, at the last gate); ends with the turn. */
        var gateWatch: Job? = null
        /** Starts [gateWatch] for the context now in the transport's hands (below, at the last gate). */
        var watchGate: (TeeContext) -> Unit = {}
        /**
         * The place picked is still this turn's, at the address and with the key of its tap. Read all through the wait for a busy near.ai: a
         * running turn goes on when another place is picked, and a message that only waits to be sent does not.
         */
        fun placeStillPicked() = !deleted() && addressStillHolds(place, at.key) &&
            provider()?.let { it.id == place.id && it.model == place.model && it.endpoint == place.endpoint } == true
        /** The request that goes out now is a try after "busy", held to all a first send is ([nextTry]). */
        var trying = false
        /** Before a try: all a first send reads, read again; set where the last gate is, below. Throws [StoppedBetweenRounds]. */
        var nextTry: suspend () -> TeeContext? = { throw StoppedBetweenRounds(BusyCopy.CHECKS_CHANGED) }
        /** The context the turn's requests are sealed with: the last gate's, then a later round's ([nextRound]). */
        var turnContext: TeeContext? = null

        /**
         * Before a turn's follow-up request. Throws [StoppedBetweenRounds] when it may not go. N2 (the maintainer's call, 2026-12-22): a
         * record that replaced the turn's is moved to when it passes, asks nothing, and names the same key service; its checks may still
         * be running, so they are waited for as a send waits (the settle), and one that does not pass ends the turn. Returns the context
         * to seal the next request with. After the wait everything is read again, and nothing suspends between that and the request.
         */
        suspend fun nextRound(): TeeContext? {
            trying = false; turnContext?.tryStoppedBecause = null
            val turn = turnContext
            val s = session?.takeIf { it.ownsTurn(place) }
            if (turn != null && s != null && s.attestation !== turn.attestation) {
                s.settleVerifiers(waitingUpToMs = s.verifierSettleTimeoutMs)
                val fresh = if (s.ownsTurn(place)) s.freshTeeContext(turn) else null
                // the reasons that name themselves first: a hard failure, a rejected key
                val refusal = roundGate(fresh ?: turn)
                if (refusal != null || fresh?.e2eePeer == null || s.sendPending || s.sendPolicy != TrustSendPolicy.ALLOW ||
                    fresh.attestation.keyService != turn.attestation.keyService) throw StoppedBetweenRounds(refusal ?: ROUND_STOPPED)
                ageAnswered = false
                turnContext = fresh
                watchGate(fresh)
                return fresh
            }
            roundGate(turn)?.let { throw StoppedBetweenRounds(it) }
            return turn
        }

        fun engine(context: TeeContext?): GenerationEngine {
            val callbacks = object : StreamCallbacks {
                override fun onText(text: String) {
                    if (stopped() || !isLive(g)) return
                    // The engine reports the WHOLE reply so far, every chunk. The machine appends what it is sent (the
                    // kit's tokens are deltas), so a per-chunk event made it hold every prefix — quadratic growth on
                    // every provider (#51 follow-up). iOS sends `.firstToken(live, text: llm.output)` once and never a
                    // per-chunk `.token` (ChatViewModel.swift:607): the streaming text lives here, in ctx.text, and
                    // persistRow saves that on stop and finish.
                    if (text.isNotEmpty()) {
                        ctx.text = text; ctx.held = ""
                        if (replies.state == ai.teemoon.chat.ReplyState.REQUESTING) fire(ai.teemoon.chat.ReplyEvent.FirstToken(g, text))
                    }
                    if (text.isNotEmpty() && generation.markFirstToken(now())) onFirstToken(place)
                    generation.output = text
                    // The first text of Think Harder's new reply takes the old one out, in the same update.
                    replaceStreamingText(text, generation.superseding.takeIf { it.isActive && !it.swapped && text.isNotEmpty() }?.noteText(text))
                    // Words are on the screen: if they pause, the chip names who is waited for. "thinking…" is for reasoning being written: its own
                    // callback says so (onModelStarted), and a server that writes it into the text leaves its tag open.
                    if (text.isNotEmpty()) { val waits = waitName.takeUnless { "<think>" in text && "</think>" !in text }
                        if (_state.value.waitingOn != waits) _state.update { it.copy(waitingOn = waits) } }
                }
                override fun onTextHeld(held: String) { if (!stopped() && isLive(g)) ctx.held = held }
                // Every callback below is the stopped turn's no more (G1, pm sweep 2026-11-06): a stop, then a send, and
                // the old search's sources joined the new reply, its spinners and its success landed on the new turn.
                override fun onAwaitingModel(turn: Int, awaiting: Boolean) {
                    if (stopped()) return
                    generation.noteAwaiting(turn, awaiting)
                    _state.update { it.copy(awaitingModel = generation.isAwaitingModel, waitingOn = if (awaiting) waitName else it.waitingOn) }
                }
                override fun onModelStarted() {
                    if (stopped()) return
                    _state.update { it.copy(waitingOn = null) }
                }
                override fun onReplyFinished() {
                    if (stopped()) return
                    _state.update { it.copy(isReplyFinished = true) }
                }
                override fun onAwaitingResponse(turn: Int, sentAt: java.time.Instant?) {
                    if (stopped()) return
                    // a refused level is sent again without it: the chip stops claiming one
                    _state.update { it.copy(thinkHarderLevel = it.thinkHarderLevel?.takeUnless { ReasoningEffort.wasRefused(place) }) }
                }
                // ONE assistant message per turn, as on iOS: the engine emits CUMULATIVE text across rounds, so
                // opening a second bubble here re-rendered round one's text inside it.
                //
                // Nothing is kept here any more. This used to append to a `toolRecords` list that ChatScreen drew as
                // always-open panels above the reply — an Android-only surface that showed, uncollapsed, what the
                // debug card already shows properly: `RequestDebugCard` renders `info.toolCalls` through
                // `ToolCallRow`, collapsed behind a chevron, which is exactly iOS's CollapsibleDebugRow. Two
                // surfaces for one fact, and the extra one put 29,527 characters of search XML over the answer
                // (2026-09-22). Live feedback that a tool is running is the ActivityChip's job and always was.
                override fun onToolRound(call: ToolCallState, result: String) {}
                override fun onSourcesFound(sources: List<GroundingSource>) {
                    if (stopped()) return
                    generation.noteSources(sources)
                    _state.update { it.copy(sources = generation.groundingSources.toList()) }
                }
                override fun onQueriesFound(queries: List<String>) {
                    if (stopped()) return
                    generation.noteQueries(queries)
                    _state.update { it.copy(isExecutingTools = true) }
                }
                override fun onToolExecutionEnded() {
                    if (stopped()) return
                    generation.noteToolExecutionEnded()
                    // the follow-up request is next, and nothing of it has been written
                    _state.update { it.copy(isExecutingTools = false, waitingOn = waitName) }
                }
                override fun onWarning(message: String) = TurnWarnings.log(message)
                override fun onSuccess(result: RequestResult) {
                    if (stopped()) return
                    lastResult = result
                    generation.recordSuccess(result, providerName, model, tid)
                    _state.update { it.copy(lastRequestDebugInfo = generation.lastRequestDebugInfo) }
                }
                // The signature check no longer holds the turn (iOS: it added ≥2 s after the last token): its verdict
                // lands here afterwards. The session counts it only while the same provider is selected — a verdict that
                // lands after a switch must not count for the new one; the card takes it only for the same send.
                override val verifiesAfterTurn: Boolean get() = session != null
                override fun onVerified(verification: ResponseVerification) {
                    viewModelScope.launch {
                        generation.applyLateVerification(verification, tid, startMs)
                        session?.signatureAnswered(verification, assistantId, place, tid)
                        if (session?.ownsTurn(place) == true) session.recordVerification(verification)
                        _state.update { it.copy(lastRequestDebugInfo = generation.lastRequestDebugInfo) }
                    }
                }
                // Persist the reply as soon as its text is final — before the signature check, which can take seconds.
                override fun onTurnText(text: String) {
                    if (persisted || stopped()) return; persisted = true
                    // What the reply CITES, as iOS saves it (GroundingSource.citedOrAll): its own links, with the search
                    // snippet where one matched — the whole search haul only when it cites nothing
                    val sources = GroundingSource.citedOrAll(text, generation.groundingSources.toList())
                    val sealed = lastResult?.isE2eeActive ?: (context?.e2eePeer != null)
                    // the thinking time when the reply thought (stamped at `</think>`), else the whole turn
                    val elapsed = _state.value.messages.lastOrNull { it.id == assistantId }?.generatingTimeMs ?: _state.value.turnStartedAtMs?.let { elapsedSince(it, now()) }
                    persistReply(text, sources, sealed, elapsed)
                }
            }
            // Resolved here, where the store is; the transport reads it per request (iOS).
            ReasoningControl.note(reasoningControl(place), place)
            return GenerationEngine(
                // every request of the turn counted as it goes to the wire: "provably sent nothing" reads it
                transport = CountingTransport(context, { sealing -> makeTransport?.invoke(place, endpoint, model, sealing, callbacks, effort, SessionAffinity.id(tid)) ?: OpenAiTransport(endpoint, model, apiKey = credential(place), authHeaderName = place.authHeaderName,
                    teeContext = sealing, extraParams = place.extraParams, providerName = providerName, effort = effort?.let { ReasoningEffort.For(it, place) }, affinityID = SessionAffinity.id(tid),
                    anthropicThinking = ai.teemoon.inference.AnthropicMessagesRequest.thinking(place), onReasoningStarted = callbacks::onModelStarted, onReplyFinished = callbacks::onReplyFinished, setupStands = { !threadGone && keyRevision(place) == at.key && placeStands(place) }) }) {
                    // on the turn's own thread, with nothing suspended between its last read and the hand-over to the transport
                    (if (requestsSent > 0) nextRound() else context).also { requestsSent++ }
                }.also { it.busy = object : CountingTransport.Busy {
                    override fun waitMs(error: LlmError, tried: Int, waitedMs: Long) =
                        if (!place.isNearAI || ctx.text.isNotEmpty() || stopped()) null else ai.teemoon.inference.BusyRetry.waitMs(error, tried, waitedMs, busyJitter())
                    override suspend fun hold(ms: Long) {
                        _state.update { s -> s.copy(providerBusy = true) }
                        var left = ms
                        while (true) {
                            if (!placeStillPicked()) throw StoppedBetweenRounds(BusyCopy.PLACE_CHANGED)
                            if (left <= 0) return
                            kotlinx.coroutines.delay(minOf(left, BUSY_LOOK_MS)); left -= BUSY_LOOK_MS
                        }
                    }
                    override suspend fun next() = nextTry().also { requestsSent++ }
                    override fun over() { if (!stopped()) _state.update { s -> s.copy(providerBusy = false) } }
                } },
                tools = tools,
                events = callbacks,
                // The ceiling is the MODEL's, not the app's, and iOS sets it in two places:
                // GenerationEngine.defaultMaxToolRounds = 4 for anything dialled over the wire,
                // and LocalLanguageModel.swift:136 passes 2 — each extra round on the phone is a
                // full re-prefill plus a serial decode, and two still allows search-then-answer.
                // This passed 2 for every provider, so a hosted model researched two rounds
                // shallower than the same model on iOS (2026-09 port review, B3).
                maxToolRounds = if (place.isLocal) LocalDefaults.MAX_TOOL_ROUNDS else ToolRoundPolicy.DEFAULT_MAX_ROUNDS,
                // Brave Answers writes its sources and its cost into the text (BraveAnswersFormat): every send, retry and Think Harder is this one engine
                groundsItsOwnAnswers = ProviderCapability.BUILT_IN_GROUNDING in place.capabilities,
                // The late signature check outlives the turn (StreamCallbacks.verifiesAfterTurn).
                lateScope = viewModelScope,
            )
        }

        /**
         * The turn provably sent nothing: the gate save's marks come off, its reply row's here and its question's as the turn
         * settles (settleQuestionSeal; one sealed before this turn stays sealed). Never called for a turn that may have sent.
         */
        fun takeGateSaveBack() {
            ctx.sentSealed = false; ctx.sealed = false; ctx.neverLeft = true
            if (!gateRowSaved) return
            gateRowTakenBack = true
            // saved directly, whatever the machine still does with this turn (a stopped one is no longer live, and its
            // row write would keep the gate's mark): the take-back always reaches the store (iOS round 18)
            if (reasking == null) store(loud = ctx.left) { r, _ -> r.setSealed(assistantId, false); r.setSentMark(assistantId, null) }
            // Think Harder's gate row is the only row its failed turn wrote: it goes (a plain turn's is rewritten, unsealed)
            if (reasking != null) deleteDurably(listOf(assistantId))
        }

        // The host wires this to TurnService so a turn survives the user leaving (TurnNotification.kt). Announced
        // HERE, at send, because process priority has to be raised before the foreground is lost — there is no
        // window between `onStop` and the kill in which to do it. Null in tests and previews.
        onTurn?.invoke(true, null, "")
        /** This send's own mark, when it goes out with one: the reply counts as encrypted only once the record it names is confirmed. */
        var sentMark: String? = null
        job = viewModelScope.launch {
            turnJob = coroutineContext[Job]
            try {
                // prepareTurn refreshes a stale record, waits for the model key, and opens the turn.
                var context = session?.prepareTurn(place)
                // the gate's wait is over: what follows is the gate's answer, then the request (TLA+ ThinkingOnlyAfterSend)
                _state.update { it.copy(waitingForVerification = false) }
                // Before engine() notes the ReasoningControl, so an Ollama box's first turn already gets its field. And BEFORE the gate
                // (1.2.2 review): it can wait up to 2 s on a home server's kind probe, and it used to run after a retry had committed
                // (its old reply deleted). Whatever changed under that wait is read by the gate below, while a retry can still
                // keep its reply.
                beforeSend(place)
                /**
                 * A question asked again may be one that must not leave the phone, and which those are can't be read any more: it was read when
                 * the turn began, and the turn has waited since (the send-path security review, 2026-12-23; iOS port pending (1.2.2)).
                 */
                fun reaskUnreadable() = (retried || reasking != null) && heldUnreadable
                /** The tap no longer stands (the chat deleted, another key, the place deleted or edited, [reaskUnreadable]): nothing is sent. */
                fun tapStands() = !deleted() && keyRevision(place) == at.key && placeStands(place) && !reaskUnreadable()
                fun refuseIfTheTapNoLongerStands() {
                    if (tapStands()) return
                    // The machine replaces an earlier reply that has no text, and the question is saved again under a new id. Its mark could
                    // not go with it now, so this refusal leaves the store and the chat exactly as they were.
                    if (reaskUnreadable()) ctx.writesNothing = true
                    fire(ai.teemoon.chat.ReplyEvent.GateRefused(g))
                    session?.takeIf { it.ownsTurn(place) }?.abandonTurn(ai.teemoon.chat.HeldSendMachine.Copy.NOT_SENT)
                    throw RefusedBeforeTheWire(ai.teemoon.chat.HeldSendMachine.Copy.NOT_SENT)
                }
                // read here, while the turn is still at its gate: a retry refused now keeps the reply it would have replaced
                refuseIfTheTapNoLongerStands()
                // A turn that started attestable never leaves unsealed, asked or not (iOS; reply-machine.json 0.6.6
                // gateWouldGoPlain, windows A and B): the tier resolved to third-party meanwhile, no peer remains, or its place
                // is no longer the one selected (iOS re-enters prepareTurn, whose ownsTurn opens nothing). Nothing is sent;
                // it ends like a decline — a fresh question back in the composer, a retry's reply kept — and the next send
                // meets the normal flow.
                fun refuseIfItWouldGoPlain() {
                    if (!startedAttestable) return
                    if (context?.e2eePeer != null && session?.ownsTurn(place) == true && ProviderCapability.ATTESTATION in place.capabilities) return
                    session?.abandonTurn(null)
                    fire(ai.teemoon.chat.ReplyEvent.GateWouldGoPlain(g))
                    throw DeclinedBeforeTheWire("")
                }
                // The gate, re-read AFTER prepareTurn settled the refresh it may have started. The composer's check
                // ran on the state before that refresh; a verdict that changed underneath it must not ride the
                // earlier answer (iOS: every other message to a host whose TLS check failed went out).
                /** Whether anything was still pending when the gate last let the turn on: [lastGate] refuses a check that began since. */
                var passedPending = false
                session?.let { s ->
                    // S30: everything pending holds the send — a verdict, a stale refetch, provenance, the tier
                    val pending = s.sendPending
                    passedPending = pending
                    ageAnswered = s.ageAccepted(pending)   // read with the gate: an answer given to this record past its hour, never an earlier one
                    // Only a confirmation for THIS record and reason (F4, iOS): "send anyway" is remembered by the session.
                    val read = postPrepare(s.sendPolicy, s.hasConfirmed(pending), pending, sealed = context?.e2eePeer != null, framing = s.blockFraming)
                    // A check that ended without an answer while the message waited for it (2026-12-24): the question comes now, with the message held for it, as it does while
                    // checks still run. It was a card, and the same question at the next tap. Evidence, and a send that would not be sealed, refuse as before.
                    val softens = read is PostPrepare.Refuse && s.sendPolicy == TrustSendPolicy.CONFIRM && s.softButSealed && context?.e2eePeer != null
                    when (val gate = if (softens) PostPrepare.ConfirmPending else read) {
                        PostPrepare.Proceed -> Unit
                        // Still checking at the settle timeout, the seal in hand: ask, don't refuse outright. The question
                        // stays with the "still running" card; "send anyway" asks it again.
                        // Still checking at the settle timeout, the seal in hand: the turn WAITS for the answer on this
                        // same reply (the kit's awaitingConfirm → confirm): "send anyway" sends it, marked sent before
                        // confirmed; "don't send" (or wait, or a dismiss) is the decline and ends it stopped.
                        PostPrepare.ConfirmPending -> {
                            val refusal = postPrepareRefusal(s.sendPolicy, false, pending) ?: ""
                            var sealed = context?.e2eePeer != null
                            fire(ai.teemoon.chat.ReplyEvent.GateNeedsConfirm(g))
                            var asked = s.confirmationKey(pending = true)
                            while (true) {
                                val answer = CompletableDeferred<Boolean>().also { stillChecking = it }
                                val kind = s.pendingKind ?: ai.teemoon.confidential.ConfidentialSession.PendingKind.HARDWARE
                                _state.update { it.copy(hardwareConfirmRequested = true, pendingAskKind = kind, askSerial = it.askSerial + 1) }
                                // F1 (the maintainer's call, 2026-12-18, both apps): an ask lives only while its chat is open. One
                                // that would be raised in a chat already left is declined at once, as cancel is (chatClosed).
                                if (!chatOpen || covered) declineUntapped()
                                // The checks this question waited for passed while it was up: nothing is asked any more. It goes down as if "wait" had been tapped, the question
                                // back in the composer, and nothing is sent. A check that ends any other way keeps it up, in the words of that end (2026-12-24, as iOS)
                                val ends = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { s.changes.collect {
                                    if (stillChecking === answer && s.ownsTurn(place) && s.checkedClean) {
                                        _state.update { it.copy(askEnded = it.askEnded + 1) }; answerStillChecking(sendIt = false)
                                    }
                                } }
                                val sendIt = try { answer.await() } finally { stillChecking = null; ends.cancel() }
                                if (!sendIt) { s.abandonTurn(refusal); throw DeclinedBeforeTheWire(refusal) }
                                // the chat was deleted between the confirm and here: nothing is sent to it (pm, as iOS, 2026-12-18)
                                if (deleted()) throw DeclinedBeforeTheWire("")
                                // F1: a confirmed "send anyway" never waits. Another chat's turn running: it fails closed with the
                                // busy card, nothing sent, and the session — the other turn's bookkeeping, its sealed flag — is not
                                // touched (no abandon, no remembered confirmation).
                                if (anyTurnLive()) { fire(ai.teemoon.chat.ReplyEvent.GateRefused(g)); throw RefusedBeforeTheWire(BUSY_NOTHING_SENT) }
                                // the ask was a wait: read here, while a retry can still keep the reply it would have replaced
                                refuseIfTheTapNoLongerStands()
                                // The record may have been replaced while the question was up: the request is sealed with the one the gate
                                // is read on below, never with the one it was asked about (1.2.2; it went out to the old record's key).
                                if (s.ownsTurn(place)) context = s.freshTeeContext(context)
                                sealed = context?.e2eePeer != null
                                // the setup or model was switched, or the tier moved, while the question was up: not this turn's to send
                                refuseIfItWouldGoPlain()
                                // The answer confirms the record it was asked about, never another (F4, sendgate.json confirmScope)...
                                // ...for the reason its words gave: "pending", or what the checks ended on under it
                                if (s.confirmationKey(s.sendPending) == (answeredKey ?: asked)) s.rememberConfirmation(s.sendPending)
                                // ...and "send" re-reads the gate NOW (reply-machine.json 0.6.4): a verdict that landed while the
                                // question was up decides. A hard one, or a soft reason nobody answered, is the kit's gateRefused —
                                // nothing is sent, the question goes back to the composer and the existing refusal shows. It
                                // used to go out unmarked (the verdict was no longer pending) to a host that had just failed.
                                val nowPending = s.sendPending
                                when (val again = postPrepare(s.sendPolicy, s.hasConfirmed(nowPending), nowPending, sealed, s.blockFraming)) {
                                    PostPrepare.Proceed -> { refuseIfItWouldGoPlain(); passedPending = nowPending; ageAnswered = s.ageAccepted(nowPending); break }
                                    PostPrepare.ConfirmPending -> asked = s.confirmationKey(pending = true)   // another record: asked again
                                    is PostPrepare.Refuse -> {
                                        fire(ai.teemoon.chat.ReplyEvent.GateRefused(g))
                                        s.abandonTurn(again.refusal); throw RefusedBeforeTheWire(again.refusal)
                                    }
                                }
                            }
                            fire(ai.teemoon.chat.ReplyEvent.Confirm(g, s.sentBeforeConfirmedMark(sealed).also { sentMark = it }))
                        }
                        is PostPrepare.Refuse -> { fire(ai.teemoon.chat.ReplyEvent.GateRefused(g)); s.abandonTurn(gate.refusal); throw RefusedBeforeTheWire(gate.refusal) }
                    }
                }
                if (mustRefuseUnsealedSend(place, context)) {
                    // FAIL CLOSED. An attested provider with no E2EE peer would reach the transport with a nil codec
                    // and send PLAINTEXT under an E2EE promise. Surface it like a generation error and send NOTHING.
                    // Booked as abandoned, not as an unsealed request: that read as plaintext-went-out once the key
                    // arrived — a hard block only a provider switch cleared.
                    fire(ai.teemoon.chat.ReplyEvent.GateRefused(g))
                    session?.abandonTurn(UNSEALED_SEND_REFUSED)
                    throw RefusedBeforeTheWire(UNSEALED_SEND_REFUSED)
                }
                refuseIfItWouldGoPlain()
                // iOS: read where the request goes out. A turn held for the "still checking" question has left GATING
                // (confirm moved it on), so it never clears a title; with no session there is nothing to ask.
                titleSendClear = replies.state == ai.teemoon.chat.ReplyState.GATING && (session?.let { it.sendPolicy == TrustSendPolicy.ALLOW && !it.sendPending } ?: true)
                // through the gate: the request goes out (the kit's gatePassed → requesting); a confirm already moved it there
                if (replies.state == ai.teemoon.chat.ReplyState.GATING)
                    fire(ai.teemoon.chat.ReplyEvent.GatePassed(g, sealed = context?.e2eePeer != null, sentBeforeConfirmed = session?.sentBeforeConfirmedMark(context?.e2eePeer != null).also { sentMark = it }))
                generation.seedDebugInfo(providerName, model, endpoint, tid, expectingE2EE = context?.e2eePeer != null)
                /** This turn's rows could not be stored: nothing is sent, and the question keeps the error card's retry. */
                fun refuseUnsaved(): Nothing {
                    ctx.sentSealed = null; ctx.neverLeft = true
                    fire(ai.teemoon.chat.ReplyEvent.Error(g, "gateSave"))
                    session?.takeIf { it.ownsTurn(place) }?.abandonTurn(GATE_SAVE_FAILED)
                    throw RefusedBeforeTheWire(GATE_SAVE_FAILED)
                }
                // NO QUESTION LEAVES UNSTORED (1.2.2): the write was started at the tap (a retry's as its request was let out just
                // above) and is waited for here, for a plain send as for a sealed one. A process killed after the request lost a
                // question that was sent. A store that refuses it sends nothing, as a failed gate save does.
                if (ctx.questionWrite?.await() == false) refuseUnsaved()
                // The request leaves now, sealed when its context carries a peer: the question's flag at the turn's end (settleQuestionSeal).
                ctx.sentSealed = context?.e2eePeer != null
                // THE GATE SAVE (pm's sealed-mark rule, the maintainer's call, 2026-12-18, as iOS): for the incident filter,
                // over-counting is safe and under-counting is not. A sealed send marks, in ONE save, its question sealed and
                // its own reply row — created now (Think Harder's too), timed now, sealed. A question that was not sealed yet
                // (a fresh send, a retry of an unsealed one) takes the gate's time; a sealed question's time NEVER moves (a
                // retry, Think Harder or "send anyway" would erase its first sealed send from an older incident window) and it
                // is never unmarked. The marks come back off only when the turn provably sent nothing (below).
                if (ctx.sentSealed == true) {
                    val qid = reasking?.id ?: userMessageId
                    val gateAt = now()
                    val questionAt = if (questionSealedBase || reasking != null) null else gateAt
                    val row = MessageEntity(id = assistantId, threadId = tid, role = "assistant", content = "", timestamp = gateAt + 1, isE2EE = true,
                        // how it is sent, on the question and the reply, in this save: a kill from here on keeps it (iOS persistSentBeforeConfirmed)
                        status = ai.teemoon.chat.ReplyStatus.INTERRUPTED.rawValue, sentBeforeConfirmed = sentMark)
                    // FAILS CLOSED (iOS round 18): the save is awaited before the request leaves; one that can't be saved sends
                    // nothing — the question stays unmarked, with the error card's retry. Ids are values captured here, and the
                    // save queues behind the retry's own question write (yield), never touching rows that write deleted.
                    kotlinx.coroutines.yield()
                    gateSaveAsked = true
                    if (!storeAwait { r, _ -> r.gateSave(qid, questionAt, row); settleStoredMark(r, row) }) refuseUnsaved()
                    val markNow = markNow(sentMark)
                    ctx.createdAtMs = gateAt + 1; ctx.sealed = true; ctx.gateSaved = true
                    _state.update { s -> s.copy(messages = s.messages.map {
                        when (it.id) { qid -> it.copy(isE2EE = true, createdAtMs = questionAt ?: it.createdAtMs, sentBeforeConfirmed = markNow); assistantId -> it.copy(createdAtMs = gateAt + 1, isE2EE = true, sentBeforeConfirmed = markNow); else -> it }
                    }) }
                    gateRowSaved = true
                }
                // THE LAST GATE (1.2.2). The gate was read before the writes above, and a verdict, a new record, a switch or a new key
                // that landed during them did not stop the send. Read again here, with the context derived again from the record it
                // reads. NOTHING SUSPENDS from here to the request: keep it that way. A refusal sent nothing, so the gate save's marks
                // come off, and the question keeps the error card's retry.
                /**
                 * [adopt] true is the last gate itself: the context is derived again from the record it reads. False reads the same
                 * gate for the context ALREADY handed to the transport (the watch below): another record than its own refuses.
                 * Another record than the one the message was marked and answered under refuses here too (as iOS, 2026-12-24): it landed while the
                 * rows were written, and the retry reads it from the start. [anotherRecord]: only a try after "busy" may move to one, by N2's rule.
                 */
                fun lastGate(adopt: Boolean = true, anotherRecord: Boolean = false): String? {
                    if (!tapStands()) return ai.teemoon.chat.HeldSendMachine.Copy.NOT_SENT
                    // the session speaks for this turn only while its place is the one selected, at the same address
                    val s = session?.takeIf { it.ownsTurn(place) && provider()?.endpoint == place.endpoint }
                    if ((startedAttestable || context != null) && (s == null || ProviderCapability.ATTESTATION !in place.capabilities)) return ai.teemoon.chat.HeldSendMachine.Copy.NOT_SENT
                    if (s != null) {
                        if (!anotherRecord && context != null && s.attestation !== context?.attestation) return postPrepareRefusal(TrustSendPolicy.CONFIRM, acceptedDegrade = false, verdictsPending = false)
                        if (adopt) {
                            val was = context?.attestation
                            context = s.freshTeeContext(context)
                            // an answer about a record's age is about that record: the one a try moves to has had none
                            if (context?.attestation !== was) ageAnswered = false
                        }
                        // N1: past its age since the gate was passed. Refused as any change is, and asked for again below
                        if (s.heldRecordExpired && !ageAnswered) return postPrepareRefusal(TrustSendPolicy.CONFIRM, acceptedDegrade = false, verdictsPending = false)
                        val pending = s.sendPending
                        // a check that began since the gate was passed has had no answer, whatever was confirmed before it
                        val confirmed = s.hasConfirmed(pending) && (!pending || passedPending)
                        if (postPrepare(s.sendPolicy, confirmed, pending, sealed = context?.e2eePeer != null, framing = s.blockFraming) != PostPrepare.Proceed)
                            return postPrepareRefusal(s.sendPolicy, confirmed, pending, s.blockFraming) ?: ai.teemoon.chat.HeldSendMachine.Copy.NOT_SENT
                    }
                    // sealed as it was marked, or not at all
                    return if (mustRefuseUnsealedSend(place, context) || (context?.e2eePeer != null) != (ctx.sentSealed == true)) UNSEALED_SEND_REFUSED else null
                }
                lastGate()?.let { refusal ->
                    takeGateSaveBack()
                    fire(ai.teemoon.chat.ReplyEvent.Error(g, "lastGate"))
                    session?.takeIf { it.ownsTurn(place) }?.let { s -> s.abandonTurn(refusal); if (s.heldRecordExpired) s.refreshAttestationIfStale() }
                    throw RefusedBeforeTheWire(refusal)
                }
                // WHERE THE REQUEST IS SEALED (1.2.2 review). The transport builds and seals on an IO thread, with the context and key
                // read just above: the record and key it seals with are the ones the last gate read, and cannot differ. What can
                // differ is the session, a few milliseconds on, while the body is built: a failed check, a new record. The main
                // thread cannot be asked from there without a wait, so it leaves word instead: every change of the session reads
                // the gate again for the context in the transport's hands and, if it refuses, marks that context
                // ([TeeContext.revokedBecause], volatile); the transport reads the mark as the last thing before the request is
                // handed to the network. No lock, no wait. Once a request has left ([TeeContext.requestLeft]) the turn is running,
                // and only a hard failure stops what follows ([roundGate], left as [TeeContext.stoppedBecause]).
                turnContext = context
                // THE LAST LOOK, with the pinned connection up and no byte written (as iOS's HTTPTransport.postSealed): the same gate once more, read where the
                // session lives. A first request and a try after "busy" are held to all the last gate asks, soft changes and the record's age included; a
                // later round to what stops a running turn. Another place picked meanwhile says nothing about this turn's checks ([roundGate]).
                watchGate = { sealing ->
                    sealing.atTheConnection = { earlier -> askedOnMain(if (earlier) ROUND_STOPPED else ai.teemoon.chat.HeldSendMachine.Copy.NOT_SENT) {
                        if (trying) roundGate(sealing) ?: lastGate(adopt = false)?.let { BusyCopy.CHECKS_CHANGED }
                        else if (earlier) roundGate(sealing)
                        else if (session?.ownsTurn(place) == false && tapStands()) roundGate(sealing)?.let { postPrepareRefusal(TrustSendPolicy.CONFIRM, acceptedDegrade = false, verdictsPending = false) }
                        else lastGate(adopt = false)
                    } }
                    gateWatch?.cancel()
                    session?.let { s -> gateWatch = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        s.changes.collect {
                            if (!sealing.requestLeft) lastGate(adopt = false)?.let { sealing.revokedBecause = it }
                            else {
                                roundGate(sealing)?.let { sealing.stoppedBecause = it }
                                if (trying && lastGate(adopt = false) != null) sealing.tryStoppedBecause = BusyCopy.CHECKS_CHANGED
                            }
                        }
                    } }
                }
                /**
                 * BEFORE A TRY AFTER "near.ai is busy" (TLA+ busy-retry; iOS port pending (1.2.2)). Up to 20 s have passed, and nothing of the reply
                 * is there: the try is a first send in all but its row. A record past its hour is asked for again and checks that run are waited
                 * for, as [ConfidentialSession.prepareTurn] does; then the last gate itself reads the tap, the place, the record's age, the
                 * policy, what is pending and the seal. It does not ask: a gate that would ask ends the turn, and its retry asks. The words
                 * never say that nothing was sent. NOTHING SUSPENDS from that read to the request.
                 */
                nextTry = {
                    trying = true
                    val before = turnContext
                    session?.takeIf { before != null && it.ownsTurn(place) }?.let { s ->
                        s.refreshAttestationIfStale()
                        if (s.e2eeKey(waitingUpToMs = 15_000) != null) s.settleVerifiers(waitingUpToMs = s.verifierSettleTimeoutMs)
                    }
                    if (!placeStillPicked()) throw StoppedBetweenRounds(BusyCopy.PLACE_CHANGED)
                    // N2's rule for a record that replaced the turn's: the same key service, or not in this turn
                    if (lastGate(anotherRecord = true) != null || context?.attestation?.keyService != before?.attestation?.keyService)
                        throw StoppedBetweenRounds(roundGate(context ?: before)?.takeIf { it != ROUND_STOPPED } ?: BusyCopy.CHECKS_CHANGED)
                    context?.tryStoppedBecause = null
                    turnContext = context
                    context?.let(watchGate)
                    context
                }
                context?.let(watchGate)
                ctx.left = true
                if (ctx.sentSealed != true) session?.takeIf { it.ownsTurn(place) }?.unsealedRequestLeaves()
                // The question's own time rides on the wire only (ChatGeneration.timeNote); the stored message stays as typed.
                val turnEngine = engine(context)
                val answer = turnEngine.run(history, noted(prompt, askedAt), promptImages)
                // Stopped while the engine was finishing a read that outlived the stop: the turn ends as a stop, and
                // the answer it brought back is neither saved nor shown.
                coroutineContext.ensureActive()
                generation.output = answer
                lastResult?.teeVerification?.let { session?.signatureAnswered(it, assistantId, place, tid) }
                // The session records what actually went out: sealed, or plaintext to a non-attesting provider.
                session?.finishTurn(isE2EEActive = lastResult?.isE2eeActive ?: (if (context != null) false else null), error = null, verification = lastResult?.teeVerification, place = place, requestHeaders = lastResult?.requestHeaders, sentOn = sentMark?.substringAfter('|'))
                lastResult?.isE2eeActive?.let { ctx.sentSealed = ctx.sentSealed == true || it }   // a mark never comes back off once sent
                // Normally persisted by onTurnText already; this is the fallback for a transport that never reported final text.
                val cited = GroundingSource.citedOrAll(answer, generation.groundingSources.toList())
                if (!persisted) { persisted = true; persistReply(answer, cited, lastResult?.isE2eeActive ?: false, null) }
                // a transport that never streamed: its answer is the reply's text
                // (iOS ChatViewModel.swift:702: the one firstToken, from the final output)
                if (answer.isNotBlank() && ctx.text.isEmpty()) { ctx.text = answer; fire(ai.teemoon.chat.ReplyEvent.FirstToken(g, answer)) }
                // the turn ends: the machine writes the row once — complete, cut short (G4), or failed when nothing came back
                fire(replyEnd(g, turnEngine.lastTurn))
                // F2: only a phone turn that COMPLETED (not cut off, not failed) answers its phone-only question; from here it
                // is the chat's like any other turn
                if (phoneAnswers.isNotEmpty() && replies.state == ai.teemoon.chat.ReplyState.COMPLETE && answer.isNotBlank()) heldSends?.phoneAnswered(tid, phoneAnswers)
                // rule 2: a completed turn on a phone model ends that model's holds in the chat (it asked or answered them)
                // only the held questions it SENT leave the holds (one trimmed out keeps its hold); their marks stay
                if (phoneTurn && replies.state == ai.teemoon.chat.ReplyState.COMPLETE) place.localModelID?.let {
                    heldSends?.turnCompleted(tid, it, carried = carriedHeld, answered = phoneAnswers + setOfNotNull(releasedFrom, userMessageId)) }
                // (a retry's old rows left the holds and the phone-only set when their delete landed — replaceQuestion above)
                // The rail stays with the message it belongs to, as the persisted row does.
                stampReply(assistantId, sources = cited, isE2EE = lastResult?.isE2eeActive ?: false)
                // silent by rule: a title that cannot be asked for is never the turn's failure (it is already saved)
                try { requestTitleIfDue(place, at.key, assistantId, replies.state, titleSendClear) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { TurnWarnings.log("title request not started: $e") }
                val emptyReply = generation.finishGeneration(providerName, endpoint, tid, lastResult?.toolCalls ?: emptyList(), lastResult, now())
                if (emptyReply != null) _state.update { it.copy(error = emptyReply.userMessage, lastError = emptyReply) }
                // The offer attaches to the message its turn produced; a later turn does not erase it.
                generation.attachPendingOffer(assistantId)
                // ...and is the app's pending search retry: a key Brave accepts from ANY route re-asks its question (#67)
                if (generation.offerByMessageID.containsKey(assistantId)) {
                    searchRetry?.offerRaised(tid, userMessageId, place.id, place.model, place.endpoint)
                    // the card's own pin (audit L2): its key re-asks at this place, model and address, or nowhere
                    generation.offerPinByMessageID[assistantId] = ChatGeneration.PendingSearchRetry(tid, userMessageId, place.id, place.model, SearchKeyRetry.endpointOf(place.endpoint))
                }
                _state.update { it.copy(offers = generation.offerByMessageID.toMap(), lastRequestDebugInfo = generation.lastRequestDebugInfo) }
                onTurn?.invoke(false, TurnOutcome.SUCCEEDED, answer)
            } catch (e: kotlinx.coroutines.CancellationException) {
                onTurn?.invoke(false, TurnOutcome.STOPPED, "")
                // A STOP, not a failure. stop() cancels this job; the cancellation unwinds through the transport's
                // collector and, before this line, was caught below as "An unexpected error occurred …
                // StandaloneCoroutine was cancelled" — an error card for the user's own tap (Pixel 10 Pro,
                // 2026-09-16). What streamed stays; nothing is recorded against the session; the finally settles.
                throw e
            } catch (e: DeclinedBeforeTheWire) {
                // The user's own "don't send" (or wait, or a dismiss): the machine already ended the turn — returned,
                // restored or stopped — and no card repeats their choice (iOS returnGatedQuestion). A refusal is gateRefused's.
                onTurn?.invoke(false, TurnOutcome.STOPPED, "")
            } catch (e: Throwable) {
                // Refused where it is sealed (TeeContext.refusalAtSeal), or stopped between two rounds (roundGate). Before the turn's
                // first request nothing was sent: it ends as a refusal at the last gate does. After one, the turn stops there: the
                // text so far stays (the kit's stream that ended early: cut short with text, failed without), and the hard block's
                // message shows. Never "nothing was sent" for a turn whose earlier request left.
                val revoked = (e as? LlmError)?.underlyingError as? ai.teemoon.confidential.SealRevoked
                val stoppedMidTurn = (e as? StoppedBetweenRounds)?.refusal ?: revoked?.takeIf { it.afterARequest }?.let { roundGate(turnContext) ?: it.reason }
                val revokedUnsent = revoked != null && !revoked.afterARequest
                if (revokedUnsent) ctx.left = false   // its rows are an unsent turn's again (store's loud)
                // A refused gateway pin sent nothing, but on a LATER request (after a tool round), or after any reply text, it is a refusal after
                // bytes too (review of the pin-refusal round, item 2): the card and the session read it as such.
                val pin = (e as? LlmError)?.underlyingError as? ai.teemoon.confidential.GatewayPinRefused
                val pinAfterBytes = pin != null && (pin.requestBytesWritten || requestsSent > 1 || ctx.text.isNotEmpty())
                // the line of a failure that has none of its own; an earlier request of the turn that left (a search round, a try after "busy", one sent
                // again without its effort) may not be denied
                val network = if (stoppedMidTurn != null || e is RefusedBeforeTheWire || e is LlmError && !pinAfterBytes) null else
                    NetworkFailure.of(e, answerStarted = generation.output.isNotEmpty(), selfHosted = place.isSelfHosted, online = isOnline(), earlierRequestLeft = requestsSent > 1)
                // Read before the machine writes the row: the card and the mark under the question never contradict each other.
                if (stoppedMidTurn == null) ctx.neverLeft = ctx.neverLeft || revokedUnsent || e is RefusedBeforeTheWire || pin != null && !pinAfterBytes || network?.sentNothing == true ||
                    (e as? LlmError)?.underlyingError === ai.teemoon.confidential.E2EEError.EncryptionFailed && requestsSent <= 1
                // the machine ends the turn: undecryptable is its own status (G5); anything else failed (its row empty)
                if (e !is RefusedBeforeTheWire) fire(when {
                    stoppedMidTurn != null -> ai.teemoon.chat.ReplyEvent.StreamEndedWithoutDone(g)
                    (e as? LlmError)?.underlyingError === ai.teemoon.confidential.E2EEError.DecryptionFailed -> ai.teemoon.chat.ReplyEvent.DecryptFailed(g, "content")
                    // Words were shown: they stay, on disk too, as one cut short (2026-12-27: they were saved as failed, with none, and gone at the next
                    // start). The card still says what went wrong. Think Harder keeps the whole old reply instead.
                    ctx.text.isNotBlank() && reasking == null -> ai.teemoon.chat.ReplyEvent.StreamEndedWithoutDone(g)
                    else -> ai.teemoon.chat.ReplyEvent.Error(g, if (revokedUnsent) "sealRevoked" else e::class.simpleName ?: "error")
                })
                // A refused gateway pin sent nothing: finishTurn books it (refetch before the next send, never a hard verdict, never
                // shown sealed), inside the session and before anything reads the turn's E2EE flag (1.2.0, iOS)
                when {
                    // what left, left as it was marked; no error is booked against a turn the app itself stopped
                    stoppedMidTurn != null -> session?.finishTurn(isE2EEActive = ctx.sentSealed, error = null, verification = null, place = place, sentOn = sentMark?.substringAfter('|'))
                    // nothing left: abandoned, as every refusal before the wire, and the gate save's marks come off
                    revokedUnsent -> { session?.takeIf { it.ownsTurn(place) }?.let { s -> s.abandonTurn(revoked.reason); if (s.heldRecordExpired) s.refreshAttestationIfStale() }; takeGateSaveBack() }
                    e !is RefusedBeforeTheWire -> session?.finishTurn(isE2EEActive = null, error = ConfidentialSession.RequestError((e as? LlmError)?.httpStatus, e.message ?: e.toString(),
                        gatewayPinRefused = (e as? LlmError)?.underlyingError is ai.teemoon.confidential.GatewayPinRefused, requestBytesWritten = pinAfterBytes),
                        verification = null, place = place)
                }
                // The marks come back off ONLY when the turn provably sent nothing: the pin refused its FIRST request, before any
                // byte (requests are counted at the transport; a refusal on a later request — after a tool round, a resend —
                // still counts the first as sent), and nothing came back. Then the reply row is unmarked, and the question too
                // unless it was sealed before this turn. Anything else may have left: the marks stay.
                // ...and only a refusal with zero request bytes written (an OkHttp transparent retry on a reused connection
                // writes the request before the fresh handshake is refused: that refusal does not count)
                if (ctx.sentSealed == true && pin != null && !pinAfterBytes) takeGateSaveBack()
                // An unexpected error is wrapped as iOS does, so the card can name the provider and carry the URL.
                // A refusal before the wire is not unexpected: its card reads the refusal itself, as iOS's does. Anything
                // else gets iOS's cardMessage line (conformance/errorcopy.json); the exception itself stays on the card's
                // details, never in the line.
                // A pin refusal after request bytes were written may not say "nothing was sent" (iOS round 20c, 2026-12-18): it
                // takes the generic failed-send card, which claims nothing about what left.
                val failed = (e as? LlmError)?.takeUnless { pinAfterBytes || stoppedMidTurn != null } ?: LlmError(LlmError.Source.Provider(providerName),
                    stoppedMidTurn ?: if (e is RefusedBeforeTheWire) e.refusal
                    else NetworkFailure.cardMessage(e, providerName, network ?: NetworkFailure.OTHER),
                    url = endpoint, underlyingError = e)
                // near.ai's "busy" in the app's own words; the provider's sentence stays in the card's details
                val llm = BusyCopy.line(failed, providerName, place.isNearAI)?.let(failed::saying) ?: failed
                generation.lastError = llm; generation.lastErrorThreadID = tid
                _state.update { it.copy(error = llm.userMessage, lastError = llm, lastErrorPlace = place.answering) }
                onTurn?.invoke(false, TurnOutcome.FAILED, "")
            } finally {
                gateWatch?.cancel()
                generation.endTurn()
                // A failed, stopped or empty Think Harder: the question keeps its old answer, and no partial reply.
                restoreSuperseded()
                // ...but a SEALED Think Harder that passed its gate keeps its own gate row, visible (pm, as iOS, 2026-12-18:
                // honest — something may have left): "stopped" when the user stopped it after text, else "didn't finish".
                if (reasking != null && gateRowSaved && !gateRowTakenBack && !thinkHarderReplaced) {
                    val status = if (stopped() && ctx.text.isNotEmpty()) ai.teemoon.chat.ReplyStatus.STOPPED else ai.teemoon.chat.ReplyStatus.INTERRUPTED
                    val row = MessageEntity(id = assistantId, threadId = tid, role = "assistant", content = ctx.text, timestamp = ctx.createdAtMs, isE2EE = true, status = status.rawValue,
                        sentBeforeConfirmed = markNow(sentMark).takeUnless { ctx.neverLeft || !ctx.left })
                    store { r, _ -> r.addMessage(row.id, row.threadId, row.role, row.content, row.timestamp, isE2EE = true, status = row.status, sentBeforeConfirmed = row.sentBeforeConfirmed); settleStoredMark(r, row) }
                    _state.update { s -> if (s.messages.any { it.id == assistantId }) s else s.copy(messages = s.messages + ChatMessage("assistant", ctx.text, id = assistantId,
                        createdAtMs = ctx.createdAtMs, isE2EE = true, sentBeforeConfirmed = row.sentBeforeConfirmed, status = row.status, marker = ai.teemoon.chat.ReplyStatus.reloadMarker(status)?.rawValue)) }
                }
                settleQuestionSeal(reasking?.id ?: userMessageId, questionSealedBase || ctx.sentSealed == true, loud = ctx.left)
                // a message that never left says nothing of how it was sent, as its reply does not ([persistRow]); the question goes back to what an earlier send said
                if (gateSaveAsked && (ctx.neverLeft || !ctx.left)) {
                    val qid = reasking?.id ?: userMessageId; val was = markNow(questionMarkBase)
                    _state.update { s -> s.copy(messages = s.messages.map { if (it.id == qid) it.copy(sentBeforeConfirmed = was) else it }) }
                    store(loud = ctx.left) { r, _ -> r.setSentMark(qid, was) }
                }
                // a reply in its chat counts for the trust page's "signed" step from here, with or without a signature
                if (ctx.left && !ctx.neverLeft && ProviderCapability.ATTESTATION in place.capabilities) _state.value.messages.let { all ->
                    if (all.any { it.id == assistantId && it.text.isNotBlank() }) session?.replyEnded(assistantId, place, tid, all.mapTo(HashSet()) { it.id }) }
                settle()
                // #65 4a rule 4: the released turn's "sending" line goes here, not on its screen (which may be gone), and
                // every shown chat re-checks its own hold now that no turn is live.
                heldSends?.turnEnded(tid)
            }
        }
        return true
    }

    /**
     * Turn lifecycle for the host: (inFlight, outcome, reply). Set by MainActivity, which has the Context the
     * service needs; the view model stays free of Android imports.
     */
    var onTurn: ((Boolean, TurnOutcome?, String) -> Unit)? = null

    fun stop() { OpenAiTransport.endQuietReads(); fire(ai.teemoon.chat.ReplyEvent.UserStop); generation.stop(); job?.cancel(); restoreSuperseded(); settle() }

    /**
     * The chat list deleted this thread (A4, pm sweep 2026-11-06). Its turn stops, and nothing more is written to it: the
     * reply's save hit the thread's CASCADE foreign key in a bare launch — an uncaught throw that crashed the app.
     */
    // the chat's holds go only after its delete succeeds (MainActivity's `after`: HeldSendMachine.forget), never at the tap
    // (the Fable check of the durable-delete tip, L-4): nothing is released from a chat whose delete was tapped (deleted())
    fun threadDeleted() { threadGone = true; chatClosed(); searchRetry?.threadDeleted(threadId ?: ""); fire(ai.teemoon.chat.ReplyEvent.DeleteChat); threadGone = true; titleJob?.cancel(); stop() }

    /** The delete failed and the chat is back (ChatDeletion): writes to it land again. The stopped turn stays stopped. */
    fun threadRestored() { threadGone = false }

    /** Set by the host to take this view model out of its registry (AppState.openChats). */
    var onCleared: (() -> Unit)? = null
    override fun onCleared() { onCleared?.invoke(); super.onCleared() }
    @Volatile private var threadGone = false

    // MARK: Generated titles (docs/CHAT_TITLES.md; iOS; none for an on-device chat in 1.2.0)

    /**
     * A cloud title request's lifetime for the host (true as it starts, false as it ends), which keeps the background-reply service
     * up across it (TurnService.holdForTitle). Started inside the turn, before onTurn(false), so the service never drops between
     * the reply and its title (fix/120-bg-title: iOS lost near.ai titles that ran after a background reply, -1005 after 284 s).
     */
    var onTitleWork: ((Boolean) -> Unit)? = null

    private class DroppedTitle(val place: Provider, val key: Int, val replyId: String, val sendClear: Boolean)
    @Volatile private var droppedTitle: DroppedTitle? = null

    /**
     * iOS `appBecameActive`: the host calls this when the chat is opened and when the app comes back to the foreground. A
     * cloud title lost on the way ([ChatTitleRequest.lostOnTheWay], or its job cancelled) is asked once more, through every guard
     * again (the trigger, the send policy, the seal); a second loss is final. A refused title is never retried. In memory only.
     */
    fun retryDroppedTitle() {
        val d = droppedTitle ?: return
        droppedTitle = null
        viewModelScope.launch {
            try { threadId?.let(ChatTitlesThisLaunch::remove); requestTitleIfDue(d.place, d.key, d.replyId, ai.teemoon.chat.ReplyState.COMPLETE, d.sendClear, retry = true) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { TurnWarnings.log("title retry not started: $e") }
        }
    }

    /** The title request in flight, if any; tests join it. */
    @Volatile internal var titleJob: Job? = null

    /**
     * After the reply is saved. Failures are silent: no error card, no `lastError`; one that dropped on the wire is retried once
     * ([retryDroppedTitle]), anything else is final and the chat keeps ThreadListTitle's rule.
     * The request is the chat's own: the place that took the turn, its own endpoint, key and E2EE path (a fresh context from the
     * session, never a new destination), through the same send policy. It is never `send`, and never the session's
     * prepareTurn / finishTurn / abandonTurn (a title is not a message).
     */
    private suspend fun requestTitleIfDue(place: Provider, key: Int, replyId: String, ended: ai.teemoon.chat.ReplyState, sendClear: Boolean, retry: Boolean = false) {
        // No title for an on-device chat in 1.2.0: it keeps its first-words title (the maintainer, in pm and ios, 2026-12-10: "No on-device
        // titles in 1.2.0 … Both apps, for parity"). A title run on the shared engine cost the chat's next turn (+26% turn end on a
        // return, Pixel 10 Pro, 2026-12-10), and the aside conversation that avoided it leaked on the iPhone (+~90 MB a title).
        // The queue-and-aside design is parked for 1.2.1 on fix/121-ondevice-title-queue (d2549824).
        if (place.isLocal) return
        // UNREADABLE: no title request — it would carry a question that may be one that must not leave
        if (heldUnreadable) return
        val r = repo ?: return; val tid = threadId ?: return
        if (threadGone) return
        val messages = _state.value.messages
        val reply = messages.firstOrNull { it.id == replyId } ?: return
        val row = r.thread(tid)
        val trigger = ai.teemoon.chat.ChatTitleTrigger.State(
            turnEnd = titleTurnEnd(ended), completedReplies = completedReplies(messages), storedTitle = row?.title,
            source = ai.teemoon.chat.ChatTitleSource.fromRaw(row?.titleSource), settingOn = generatedTitlesEnabled(),
            sendClear = sendClear, triedThisLaunch = ChatTitlesThisLaunch.contains(tid), owed = ChatTitlesOwed.contains(tid))
        if (!ai.teemoon.chat.ChatTitleTrigger.shouldRequest(trigger)) {
            // #46: due but for the send (sent on "send anyway" while a check ran): the next clear completed reply asks instead.
            if (ai.teemoon.chat.ChatTitleTrigger.owesTitle(trigger)) ChatTitlesOwed.add(tid)
            return
        }
        ChatTitlesThisLaunch.add(tid)
        // #46: the re-read below found the send not clear. Nothing went out, so it is not the launch's try: owed to the next clear reply.
        val notClear = { ChatTitlesThisLaunch.remove(tid); ChatTitlesOwed.add(tid) }
        // F1 (security review of the phone-only round): never a phone-only question — in a new chat the first user message can be one held
        // for the phone, and this request goes to the cloud. The chat's first question this place may see stands in for it.
        val phoneOnly = phoneOnlyIds()
        val firstQuestion = messages.firstOrNull { it.role == "user" && it.id !in phoneOnly }
        val firstUserText = firstQuestion?.text ?: ""
        val firstReply = reply.text
        // Re-read now: never weaker than the turn's path (an attested model goes sealed or not at all), never an ask. The place first: one
        // deleted or edited while the reply streamed got the chat's first words at its old address, with whatever key it has now.
        // EVERY guard that can move is in this one function, and it is read three times: here, as the first step of the coroutine that
        // sends (it may wait for the main thread, and what stood before the wait is not what stands after it; the send-path security
        // review, 2026-12-23; iOS port pending (1.2.2)), and before the request is sent once more without a refused effort field
        // ([ai.teemoon.inference.Resend]).
        /** What a title needs of [s], without the key: read again while the title is sealed. */
        fun clears(s: ConfidentialSession) = s.ownsTurn(place) && s.sendPolicy == TrustSendPolicy.ALLOW && !s.sendPending && !s.heldRecordExpired && !s.heldRecordPinRefused
        fun clearedFor(): TitleClear? {
            if (deleted() || !generatedTitlesEnabled()) return null
            // a question that may not leave the phone: known by now, or no longer known
            if (heldUnreadable || (firstQuestion != null && firstQuestion.id in phoneOnlyIds())) return null
            if (!addressStillHolds(place, key)) return null
            val s = session
            // A check counts for an hour, and a record whose gateway pin a send refused is asked for again first (N1, N3), for a title as for
            // a message (security review, 2026-12-23; iOS port pending (1.2.2)). The policy reads neither while nothing has failed and no
            // refetch is in flight: a reply that streamed past the hour, or a dropped title tried again after the phone slept, was sealed
            // to that record's key. Not clear: the title is owed to the next reply, whose send asks for the record again.
            if (s != null && !clears(s)) return null
            if (ProviderCapability.ATTESTATION !in place.capabilities) return TitleClear(null)
            return s?.currentTeeContext()?.takeIf { it.e2eePeer != null }?.let(::TitleClear)
        }
        val make = makeTitleTransport ?: return
        clearedFor() ?: return notClear()
        // A title holds the background-reply service until it ends (onTitleWork).
        onTitleWork?.invoke(true)
        titleJob = viewModelScope.launch {
            // one retry per chat
            var watch: Job? = null
            var refusedAtTheConnection = false
            /**
             * A title goes only on the record it was sealed to, while that is still the session's and still passes: its body is built and sealed on
             * another thread, so every change of the session meanwhile leaves word on the context, as for a message ([gateWatch]).
             */
            fun watched(tee: TeeContext?) {
                watch?.cancel(); val s = session ?: return; if (tee == null) return
                tee.atTheConnection = { askedOnMain(ROUND_STOPPED) { if (clearedFor()?.tee?.attestation === tee.attestation) null else ROUND_STOPPED.also { refusedAtTheConnection = true } } }
                watch = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    s.changes.collect { if (!tee.requestLeft && (s.attestation !== tee.attestation || !clears(s))) tee.revokedBecause = ROUND_STOPPED } }
            }
            val lost = { if (!retry && !threadGone) droppedTitle = DroppedTitle(place, key, replyId, sendClear) }
            try {
                // NOTHING BEFORE THIS READ, and nothing suspends from it to the request: what it says is what the request is built with
                val clear = clearedFor() ?: run { notClear(); return@launch }
                ChatTitlesOwed.remove(tid)
                val transport = make(place, clear.tee) ?: return@launch
                watched(clear.tee)
                val again = ai.teemoon.inference.Resend {
                    val now = clearedFor() ?: run { notClear(); throw StoppedBetweenRounds(ROUND_STOPPED) }
                    // the session derives a context anew at every read: the same record's is the one the request was built with
                    if (now.tee?.attestation === clear.tee?.attestation) transport else make(place, now.tee)?.also { watched(now.tee) } ?: throw StoppedBetweenRounds(ROUND_STOPPED)
                }
                val sealed = clear.tee?.e2eePeer != null
                val outcome = try { kotlinx.coroutines.withContext(again) { ChatTitleRequest.run(transport, place, tid, sealed, firstUserText, firstReply) } }
                    catch (e: kotlinx.coroutines.CancellationException) { lost(); throw e }   // iOS: CancellationError is lost on the way
                _state.update { it.copy(titleRequestDebugInfo = outcome.debugInfo, titleRequestReplyId = replyId) }
                if (refusedAtTheConnection || clear.tee?.let { it.revokedBecause != null && !it.requestLeft } == true) { notClear(); return@launch }
                if (outcome.dropped) lost()
                val title = outcome.reply?.let(ai.teemoon.chat.ChatTitleSanitiser::title) ?: return@launch
                // Checked against the row as it is NOW: a rename or import that landed while the request ran wins (storeGeneratedTitle).
                writes.withLock { if (!threadGone) r.storeGeneratedTitle(tid, title) }
            } finally { watch?.cancel(); onTitleWork?.invoke(false) }
        }
    }

    /** One store write, awaited: false when it could not be made (the chat deleted, the store refused). Never throws but cancellation. */
    private suspend fun storeAwait(write: suspend (ai.teemoon.chat.ChatRepository, String) -> Unit): Boolean {
        val r = repo ?: return true; val t = threadId ?: return true
        if (threadGone) return false
        return try { writes.withLock { threadReady(); if (!threadGone) write(r, t) }; !threadGone }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { runCatching { TurnWarnings.log("gate save failed: $e") }; false }   // the log never decides the refusal
    }

    /** [storeAwait] started now, in its place in the queue, for a turn that waits on it later; never throws but cancellation. */
    private fun storeTold(write: suspend (ai.teemoon.chat.ChatRepository, String) -> Unit): Deferred<Boolean> = viewModelScope.async { storeAwait(write) }

    /**
     * One store write for this thread, skipped once it is deleted; a write already in flight when it went is dropped.
     * [loud] false: a row of a turn whose request has not left. That turn waits on the store itself and refuses on screen
     * (GATE_SAVE_FAILED); a crash here would take the refusal, and the question it keeps, off the screen with it.
     */
    private fun store(loud: Boolean = true, write: suspend (ai.teemoon.chat.ChatRepository, String) -> Unit) {
        val r = repo ?: return; val t = threadId ?: return
        if (threadGone) return
        viewModelScope.launch {
            // one write at a time, in the order asked (Mutex is FIFO): a reply's "interrupted" row must land before its end
            try { writes.withLock { threadReady(); if (!threadGone) write(r, t) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                // Fail loud unless the thread is gone: then the write raced the delete, and there is nothing to keep it in.
                if (!threadGone && loud) throw e
                runCatching { TurnWarnings.log(if (threadGone) "write to deleted thread dropped: $e" else "write of an unsent turn failed: $e") }
            }
        }
    }

    /**
     * The error card's "this model can't search the web — turn off & retry". Grounding is off by the time this runs,
     * and the thread is marked DECLINED as well: keyless, makeGroundingTools still attaches web_search (it is the
     * offer's trigger), so turning search off alone re-sent the same schema and the model refused it with the same
     * 400 — the retry could never answer (the B4 journey, 2026-10-04). iOS closed the same gap that day (0a4df3c,
     * ConversationView declines the thread before the retry).
     */
    fun disableWebSearchAndRetry() {
        generation.declineOffer(threadId ?: "", _state.value.offers.keys)
        searchRetry?.offerSettled(threadId ?: "")
        _state.update { it.copy(offers = emptyMap()) }
        retryLastTurn()
    }

    /** Asks the last question again (the error card's retry, and the search-off retry above). [effort]: Think Harder's gated path. */
    fun retryLastTurn(acceptedDegrade: Boolean = false, downgradeAskShown: Boolean = false, effort: ReasoningEffort = ReasoningEffort.CHAT_DEFAULT, askedKey: String? = null) {
        val last = retryTarget() ?: return
        retry(from = last, acceptedDegrade = acceptedDegrade, downgradeAskShown = downgradeAskShown, effort = effort, askedKey = askedKey)
    }

    /**
     * The question the error card's controls ask — retry, send anyway, re-verify — the chat's last one. It used to prefer an
     * ended hold's question, so a failed cloud turn's retry re-asked the held one instead (send-path review of the not-sent round,
     * item 4). A not-sent question has its own retry on its row ([notSent], [retryQuestion]).
     */
    fun retryTarget(): ChatMessage? = if (heldUnreadable) null else _state.value.messages.lastOrNull { it.role == "user" }

    /** Whether a message may wait for a download (HeldSendMachine.mayHold): off, sending meanwhile is the "still downloading" alert. */
    val mayHold: Boolean get() = heldSends?.mayHold == true

    /**
     * The held-send key can't be read (HeldSendMachine.unreadable): no control that would act on a question that may not
     * leave is drawn — the row retry (a cut-off reply's too), the error card's retry, send anyway, re-verify resend, Think
     * Harder, remove — no hold or release is taken, and the composer and every held row show [Copy.UNREADABLE] (pm, matching
     * iOS round 10, 2026-12-18).
     */
    val heldUnreadable: Boolean get() = heldSends?.unreadable == true

    /** The retry control's words for [messageID]: "retry on gemma" on a phone-only question (it goes only there), else "retry". */
    fun retryLabel(messageID: String): String = threadId?.let { tid -> heldSends?.phoneModel(tid, messageID) }
        ?.let { ai.teemoon.chat.HeldSendMachine.Copy.retryOn(ai.teemoon.chat.HeldSendMachine.shortName(ai.teemoon.providers.LocalModelCatalog.model(it)?.displayName)) }
        ?: "retry"

    /**
     * The retry's gate (the maintainer's call, 2026-12-18): a retry of a phone-only question takes the phone model's checks,
     * not the active place's — the phone has no trust gate and no key, and a model missing or still downloading re-holds it
     * ([retry]) rather than blocking. READY for such a target; otherwise [activePlace], the active place's SendPrep.
     */
    fun retryPrep(target: ChatMessage? = retryTarget(), activePlace: () -> ai.teemoon.chat.SendPrep): ai.teemoon.chat.SendPrep =
        if (target != null && threadId?.let { heldSends?.phoneModel(it, target.id) } != null) ai.teemoon.chat.SendPrep.READY else activePlace()

    /**
     * M1 (the maintainer's parity check, 2026-12-18, both apps): every phone-only question that is not held and not running
     * is NOT SENT — its row shows the "not sent" note with "retry on <model>" ([retryQuestion]). Derived, not stored, so it
     * covers each way a question gets here: a stopped or gated hold, a phone turn that went out and was cut off or failed
     * (a cloud send after it included), and a release taken but killed before its request (RELEASING is memory only; at the
     * next launch the question is phone-only, un-held, with no reply — the "mark it ended at launch" of iOS, read here).
     */
    fun notSent(): Set<String> {
        val tid = threadId ?: return emptySet()
        val machine = heldSends ?: return emptySet()
        // unreadable: no row shows anything — ONE neutral line, under the composer only (heldLine; pm's call, 2026-12-18)
        if (machine.unreadable) return emptySet()
        // a question a completed phone turn carried is kept on the phone: no "not sent", no retry (own-turn keeps the mark)
        val phoneOnly = machine.phoneOnly(tid) - machine.keptOnPhone(tid)
        if (phoneOnly.isEmpty()) return emptySet()
        val s = _state.value
        val waiting = machine.holds(tid).flatMapTo(HashSet()) { it.messageIDs }
        // running: the release handed out and not yet asked, and the live turn's question
        val running = setOfNotNull(heldReleased?.messageID, s.messages.lastOrNull { it.role == "user" }?.id?.takeIf { s.isStreaming })
        return s.messages.filter { it.role == "user" && it.id in phoneOnly && it.id !in waiting && it.id !in running }.mapTo(LinkedHashSet()) { it.id }
    }

    /**
     * The chat's phone-only ids (HeldSendMachine.phoneOnly). FAIL CLOSED (send-path review of the not-sent round, item 5): while the
     * machine's settings key is unreadable, every user question with no completed reply is phone-only — the marks it held
     * are not known, so none of the chat's unanswered questions may leave the phone.
     */
    internal fun phoneOnlyIds(): Set<String> {
        val tid = threadId ?: return emptySet()
        val machine = heldSends ?: return emptySet()
        if (!machine.unreadable) return machine.phoneOnly(tid)
        val msgs = _state.value.messages
        // answered only by its own completed reply, paired by id (#65 lows2): a cloud reply sorting after a question is not its answer
        val owner = pairing(msgs)
        val answered = msgs.filter { completedReply(it) }.mapNotNullTo(HashSet()) { owner[it.id] }
        return msgs.filter { it.role == "user" && it.id !in answered }.mapTo(HashSet()) { it.id }
    }

    private fun completedReply(m: ChatMessage) = m.role == "assistant" && m.text.isNotBlank() && !m.streaming &&
        (m.status == null || m.status == ai.teemoon.chat.ReplyStatus.COMPLETE.rawValue)

    /**
     * The transcript without [ids]: a question left out takes its own replies with it, up to the next question (item 2) —
     * never an orphan assistant turn, at the start or anywhere — and a reply in [ids] goes by itself.
     */
    private fun leaveOut(messages: List<ChatMessage>, ids: Set<String>): List<ChatMessage> {
        if (ids.isEmpty()) return messages
        // ...and, by id (#65 lows2, LOW-1), every reply that answers a left-out question wherever it sorts: a reply stamped before
        // its question (a clock stepped back) sat outside the window and rode the request. Either rule leaves a row out.
        val owner = pairing(messages)
        var skipping = false
        return messages.filter { m ->
            if (m.role == "user") skipping = m.id in ids
            !skipping && m.id !in ids && !(m.role == "assistant" && owner[m.id] in ids)
        }
    }

    /**
     * Each reply's question (#65 lows2): the live turn's own record; else the question its id names — a send writes "m-<s>" and
     * "a-<s>" from one stamp, a Think Harder reply names the question it re-asked (#65 lows4, so a stored one pairs by id after a
     * relaunch; [ai.teemoon.chat.MessageIds.questionOfReply]) — when that question is in [msgs]; else, for a row with no such pair
     * (an import, a Think Harder reply written before lows4), the question before it. By position alone, a reply that sorted after
     * another question (a cloud reply landing after a held question once the clock was corrected) read as that question's.
     */
    private fun pairing(msgs: List<ChatMessage>): Map<String, String?> {
        val questions = msgs.filter { it.role == "user" }.mapTo(HashSet()) { it.id }
        val live = replyRows.values.associate { it.rowId to it.answers }
        var before: String? = null
        val out = HashMap<String, String?>()
        for (m in msgs) {
            if (m.role == "user") { before = m.id; continue }
            if (m.role != "assistant") continue
            out[m.id] = live[m.id]?.takeIf { it in questions }
                ?: ai.teemoon.chat.MessageIds.questionOfReply(m.id)?.takeIf { it in questions }
                ?: before
        }
        return out
    }

    /** [questionId]'s own replies, paired by id ([pairing]), in transcript order. */
    private fun ownReplies(questionId: String, msgs: List<ChatMessage> = _state.value.messages): List<ChatMessage> {
        val owner = pairing(msgs)
        return msgs.filter { it.role == "assistant" && owner[it.id] == questionId }
    }

    /**
     * The replies a cloud or home-server request leaves out ([leaveOut] over [phoneOnlyIds]): a phone reply that read an
     * unanswered phone-only question, and a phone-only question's own reply (cut off, failed). Each row says so —
     * "kept on this phone" (HeldSendMachine.Copy.KEPT_ON_PHONE; pm's parity round, 2026-12-18, as iOS has it). The same
     * rule as the wire's, so the note never says less, or more, than the request leaves out.
     */
    fun keptOnPhone(): Set<String> {
        // unreadable: every row is withheld, and the composer's one neutral line says so (no note on every reply)
        if (heldUnreadable) return emptySet()
        val msgs = _state.value.messages
        val ids = phoneOnlyIds()
        if (ids.isEmpty()) return emptySet()
        val sent = leaveOut(msgs, ids).mapTo(HashSet()) { it.id }
        // ...and the questions a completed phone turn carried without asking (they read "kept on this phone", no retry)
        val keptQuestions = threadId?.let { heldSends?.keptOnPhone(it) }.orEmpty()
        return msgs.filter { (it.role == "assistant" && !it.streaming && it.text.isNotBlank() && it.id !in sent) || (it.role == "user" && it.id in keptQuestions) }
            .mapTo(LinkedHashSet()) { it.id }
    }

    /** Item 6: the not-sent row's note — the neutral line, or, for a model that can never run on this phone, that. */
    fun notSentLine(messageID: String): String =
        if (heldUnreadable) ai.teemoon.chat.HeldSendMachine.Copy.UNREADABLE
        else if (canRetryOnPhone(messageID)) ai.teemoon.chat.HeldSendMachine.Copy.NOT_SENT else ai.teemoon.chat.HeldSendMachine.Copy.CANNOT_RUN

    /** Item 6: a not-sent question whose phone model can run here keeps "retry on <model>"; one that can never run has none. */
    fun canRetryOnPhone(messageID: String): Boolean = !heldUnreadable &&
        threadId?.let { heldSends?.phoneModel(it, messageID) }?.let(phoneCanRun) ?: true

    /**
     * Item 6 (the maintainer's call, 2026-12-18): the not-sent row's "remove", after its confirm — the question and its own
     * replies (up to the next question) leave the chat and the store, and with them its phone-only mark and any hold of it.
     * Nothing is sent. The rest of the chat stays as it is.
     */
    /** Whether the not-sent row offers "remove": not while the key is unreadable (no control acts on a held row then). */
    fun canRemove(): Boolean = !heldUnreadable

    fun removeQuestion(messageID: String) {
        if (_state.value.isStreaming || sendWaiting || heldUnreadable) return
        val msgs = _state.value.messages
        val i = msgs.indexOfFirst { it.id == messageID && it.role == "user" }
        if (i < 0) return
        // the question and its OWN replies, paired by id (#65 lows2, LOW-2): never another question's reply that sorts after it
        val ids = (listOf(msgs[i]) + ownReplies(messageID, msgs)).mapTo(LinkedHashSet()) { it.id }
        val wasLast = msgs.drop(i + 1).none { it.role == "user" }
        generation.offerByMessageID.keys.removeAll(ids)
        _state.update { s -> s.copy(messages = s.messages.filter { it.id !in ids }, offers = generation.offerByMessageID.toMap(),
            error = if (wasLast) null else s.error, lastError = if (wasLast) null else s.lastError) }
        // the row goes FIRST; its mark stays until that delete is durable (the wire model's H2: a kill between the two left the
        // row with no mark, and the next cloud request carried it; the Fable check's H1: a delete that threw still pruned)
        deleteDurably(ids)
    }

    /** A not-sent row's own retry ([notSent]): that question, to its phone model (or held again for it), wherever it sits. */
    fun retryQuestion(messageID: String) {
        val m = _state.value.messages.firstOrNull { it.id == messageID && it.role == "user" } ?: return
        retry(from = m)
    }

    /** A user question after [from] in the transcript: a retry from it would delete that later exchange. */
    private fun laterQuestion(from: ChatMessage): Boolean {
        val msgs = _state.value.messages
        val i = msgs.indexOfFirst { it.id == from.id }
        return i >= 0 && msgs.drop(i + 1).any { it.role == "user" }
    }

    /**
     * Think Harder (iOS, the maintainer 2026-10-19): the newest finished reply's question again, same provider and
     * model, at high effort with room to think, in place of that reply — and asked NOW, so its time note says so.
     * Only the newest finished reply qualifies: on an earlier one the retry would delete every later turn.
     */
    fun thinkHarder(replyId: String, acceptedDegrade: Boolean = false) {
        if (!canThinkHarder(replyId)) return
        val question = question(answeredBy = replyId) ?: return
        retry(from = question, acceptedDegrade = acceptedDegrade, effort = ReasoningEffort.THINK_HARDER)
    }

    /** The menu's gate (ConversationView.thinkHarderAction): an assistant reply that is the thread's last message, nothing generating. */
    fun canThinkHarder(replyId: String): Boolean {
        if (heldUnreadable) return false
        val s = _state.value
        val last = s.messages.lastOrNull() ?: return false
        if (s.isTurnUnderWay || last.id != replyId || last.role != "assistant") return false
        // Offered only where the selected provider has a higher level to ask for (iOS ChatView.canThinkHarder, 7cd8c10).
        val place = provider() ?: return false
        return ReasoningEffort.canThinkHarder(reasoningControl(place), place)
    }

    /**
     * The question a reply answered (iOS ChatViewModel.question(answeredBy:)): its pair by id ([pairing]), which falls back
     * to the user message just before it only for a reply with no pair. By position alone (#65 lows3), a cloud reply that
     * sorted after a held question (the clock corrected) made Think Harder ask the held question. iOS port pending (1.2.2).
     */
    fun question(answeredBy: String): ChatMessage? {
        val msgs = _state.value.messages
        if (msgs.none { it.id == answeredBy && it.role == "assistant" }) return null
        val id = pairing(msgs)[answeredBy] ?: return null
        return msgs.firstOrNull { it.id == id }
    }

    /**
     * The question's sealed flag when its turn ends: what was sent (iOS, set as the reply's is), never below the
     * flag it started from — a retry's kept flag, Think Harder's question's own — so a later plain turn never unmarks a
     * sealed question for the incident exposure filter. A question that is gone (returned to the composer, a restored
     * retry's unused row, a deleted chat) is no row: nothing is written.
     */
    private fun settleQuestionSeal(questionId: String, sealed: Boolean, loud: Boolean) {
        val shown = _state.value.messages.firstOrNull { it.id == questionId }
        if (shown != null && shown.isE2EE != sealed) _state.update { st -> st.copy(messages = st.messages.map { if (it.id == questionId) it.copy(isE2EE = sealed) else it }) }
        store(loud) { r, _ -> r.setSealed(questionId, sealed) }
    }

    /** The turn's reply, by its id (pm, 2026-12-18: a flag goes on the row it belongs to, never "the last assistant row"). */
    private fun stampReply(replyId: String, sources: List<GroundingSource>, isE2EE: Boolean) =
        _state.update { s -> s.copy(messages = s.messages.map { if (it.id == replyId) it.copy(sources = sources, isE2EE = isE2EE) else it }) }

    // MARK: - Web-search offer

    /** The paste on an offer card: the reply it stands under, and this visit to the chat. */
    private class OfferTap(val replyId: String, val visit: Int)
    private class OfferKey { lateinit var run: KeyOfferRun; var tap: OfferTap? = null }
    private val offerKeys = HashMap<String, OfferKey>()
    private fun offer(replyId: String): OfferKey = offerKeys.getOrPut(replyId) {
        OfferKey().apply { run = KeyOfferRun(verify = checkSearchKey, onAccepted = { acceptSearchKey(it, tap) }) }
    }

    /** The key check of the card under [replyId]. It is the chat's, not the card's: a key Brave accepts once the card or the chat is left is still saved. */
    internal fun offerKey(replyId: String): KeyOfferRun = offer(replyId).run

    /** A key was pasted into the card under [replyId]. */
    fun pasteSearchKey(replyId: String, key: String) {
        val card = offer(replyId); card.tap = OfferTap(replyId, visit)
        viewModelScope.launch { card.run.check(key) }
    }

    /**
     * Whether the paste may still ask its question again, as the key card's tap may ([KeyFixTap]): the chat wasn't left, no turn is under way, and
     * the card's reply is still the newest message. Otherwise the key is saved and nothing is sent.
     */
    private fun stands(tap: OfferTap): Boolean = chatOpen && tap.visit == visit && !_state.value.isTurnUnderWay && _state.value.messages.lastOrNull()?.id == tap.replyId

    /** Declining clears every card in the thread and marks it declined: keyless, the tool stops attaching here. */
    fun dismissOffer() {
        generation.declineOffer(threadId ?: "", _state.value.offers.keys)
        searchRetry?.offerSettled(threadId ?: "")
        _state.update { it.copy(offers = emptyMap()) }
    }

    /**
     * A key Brave accepted through the card: store it, then re-ask the question the offer was raised for — at the place,
     * model and address the offer was raised at, never at whatever place is current now (1.2.1 audit L2, privacy). The
     * card re-asked at the current place: ask on the device, switch to a cloud setup, paste the key into the old card,
     * and the question, its photos and the chat history went to the cloud with no tap that chose it. The Settings route
     * was pinned already (audit F1); this is the same pin. A place that differs now is not asked: the question and its
     * reply stay where they are, shown "not sent · retry" — the retry is the user's own choice of the place now.
     */
    fun acceptSearchKey(key: String) = acceptSearchKey(key, _state.value.messages.lastOrNull()?.let { OfferTap(it.id, visit) })

    /** [tap]: the paste, which Brave can answer much later. */
    private fun acceptSearchKey(key: String, tap: OfferTap?) {
        onBraveKey(key)
        // the card re-asks now: the app-wide retry must not ask it a second time when Settings later accepts a key (#67)
        searchRetry?.offerSettled(threadId ?: "")
        if (tap == null || !stands(tap)) return
        val userMessage = _state.value.messages.lastOrNull { it.role == "user" } ?: return
        // no place: say so and keep the question, as retry() does
        val place = provider() ?: run { _state.update { it.copy(needsPlace = true) }; return }
        // the newest card raised for this question; none (raised before this view model, or settled) pins nothing
        val pin = generation.offerPinByMessageID.values.lastOrNull { it.userMessageID == userMessage.id && it.threadID == (threadId ?: "") }
        if (pin == null || !SearchKeyRetry.samePlace(pin, place.id, place.model, place.endpoint)) {
            _state.update { it.copy(error = SEARCH_RETRY_NOT_SENT) }
            return
        }
        generation.pendingSearchRetry = pin
        runPendingSearchRetryIfReady()
    }

    /** Consumed even when no key was entered — a retry must never fire on a later, unrelated visit. */
    private fun runPendingSearchRetryIfReady() {
        val pending = generation.pendingSearchRetry ?: return
        generation.pendingSearchRetry = null
        if (groundingKey().isNullOrEmpty()) return
        if (pending.threadID != (threadId ?: "")) return
        val place = provider()
        if (!SearchKeyRetry.samePlace(pending, place?.id, place?.model, place?.endpoint)) return
        val message = _state.value.messages.firstOrNull { it.id == pending.userMessageID } ?: return
        retry(from = message)
    }

    /**
     * A key accepted outside the card — Settings › search — re-asks the offer's question once, back on the chat
     * (SearchKeyRetry, issue #67). Only while it is still this thread's latest question and the thread exists: a thread
     * that moved on is never rewound, a deleted one is never written. True when the question went out again.
     *
     * And only to the place, model and address it was asked of (1.2.1 audit F1): retry() sends to whatever place is current, and
     * the user can add a cloud setup (saving makes it current) and a Brave key in one settings visit. Checked here, before
     * retry() touches the transcript; the place is read in the same call retry() and send() read it in, so it cannot
     * change between the check and the request. Refused, nothing is sent, deleted or shown.
     */
    fun retryPendingSearch(pending: ChatGeneration.PendingSearchRetry): Boolean {
        val s = _state.value
        val latest = s.messages.lastOrNull { it.role == "user" }
        if (s.isTurnUnderWay || latest == null) return false
        val place = provider()
        if (!SearchKeyRetry.stillAskable(pending, threadId, threadExists = !threadGone, latestQuestionID = latest.id,
                currentPlaceID = place?.id, currentModel = place?.model, currentEndpoint = place?.endpoint)) return false
        retry(from = latest)
        return true
    }

    fun placeRequestShown() = _state.update { it.copy(needsPlace = false, needsModel = false) }
    /** The still-checking question was answered "wait" or dismissed. */
    fun hardwareConfirmShown() = _state.update { it.copy(hardwareConfirmRequested = false) }


    /**
     * Re-verify in the alert (iOS reverifyHeldTurn (iOS v1.3.0); reply-machine.json 0.6.5): it answers a still-checking
     * question by declining the held turn first (F3). A fresh send's question goes back to the composer; a retry or a
     * think harder is kept — its effort is returned — for the re-shown alert's "send anyway" to resend, and the reply it
     * would replace stands until that request goes out.
     */
    fun reverifyHeldTurn(): ReasoningEffort? {
        val kept = replies.live?.takeIf { replies.state == ai.teemoon.chat.ReplyState.AWAITING_CONFIRM }?.let { replyRows[it]?.retryEffort }
        answerStillChecking(sendIt = false)
        return kept
    }

    /** The chat's newest turn when a re-verify starts (iOS reverifyCapture): what follows runs only if it is still the newest (G6). */
    fun reverifyCapture(): Int = lastGeneration

    enum class AfterReverify { ASK, BLOCKED, GO }

    /**
     * Whether "retry check" was tapped on a hard block: what the alert drew ([drawnBlocked]) or what the session reads at the
     * tap. A hard verdict that landed after the alert was last drawn is a hard break all the same, and after one nothing is sent
     * without a new tap ([afterReverify]'s wasHardBlock).
     */
    fun reverifyTappedOnABlock(drawnBlocked: Boolean): Boolean = drawnBlocked || composerPolicy() == TrustSendPolicy.BLOCK

    /** The composer's gate would ask from a failed fetch that sendgate.json `sendRefetch` says to ask near.ai about again (iOS). */
    fun sendRefetchDue(): Boolean = session?.sendRefetchDue == true

    /** The composer's refetch before it asks ([ConfidentialSession.refetchFailedBeforeAsk]; iOS ChatViewModel.refetchBeforeAsk (iOS v1.3.0)): 10 s. */
    suspend fun refetchBeforeAsk(): Boolean = session?.refetchFailedBeforeAsk(waitingUpToMs = 10_000) == true

    /** What the composer's gate reads now, from the session (TrustPresentation's composerPolicy), not a composition's copy. */
    fun composerPolicy(): TrustSendPolicy = session?.sendPolicyAfterConfirmations ?: TrustSendPolicy.ALLOW

    /** The composer's [SendRefetchGate] reads the session through this. */
    fun sendRefetchPort(): SendRefetchGate.Port = object : SendRefetchGate.Port {
        override fun due() = sendRefetchDue()
        override suspend fun refetch() { refetchBeforeAsk() }
        override fun policy() = composerPolicy()
    }

    /**
     * iOS retryE2EEAndGenerate, after the refresh: wait until its fetch ends (backlog #78, [ConfidentialSession.reverifyOutcome]: no 10 s cap,
     * the fetch's own timeouts bound it, iOS port pending (1.2.2)), then the alert again — blocked, or the
     * question if the state still asks — or GO: run what was gated. Null: a newer turn started meanwhile (G6), or a hard block that cleared (C2: never
     * auto-send after a hard break "clears"; the user re-initiates against the settled state).
     */
    suspend fun afterReverify(wasHardBlock: Boolean, captured: Int): AfterReverify? {
        val s = session ?: return null
        // AFTER A HARD BREAK NOTHING IS SENT AUTOMATICALLY (1.2.2 review): also one that came and went while the re-verify ran. Only
        // the state at its end was read, so a hard failure that a second fetch replaced with a clean record read as "clean", and
        // the draft went with no tap after it. Every change of the session during the wait is read; a hard one makes the end an ask.
        var hard = wasHardBlock || s.degradeIsHardFailure
        kotlinx.coroutines.coroutineScope {
            val watch = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { s.changes.collect { if (s.degradeIsHardFailure) hard = true } }
            try { s.reverifyOutcome() } finally { watch.cancel() }
        }
        if (lastGeneration != captured) return null
        // blocked at the tap and clean now: nothing is asked over a green chat, and a hard failure never ends in a send (2026-12-24, as iOS). One more tap sends
        if (hard && s.checkedClean) return null
        return when {
            s.sendPolicy == TrustSendPolicy.BLOCK -> AfterReverify.BLOCKED
            hard || s.requiresE2EEConfirmation -> AfterReverify.ASK
            else -> AfterReverify.GO
        }
    }

    /**
     * "send sealed unconfirmed" on a still-checking alert that is not a held turn's (a re-shown or a composer one): the
     * answer is for (this record, pending) while a verdict is out, so the send's own gate does not ask it again.
     */
    fun confirmStillChecking(askedKey: String?) { if (askedKey != null && askKey() == askedKey) session?.takeIf { it.sendPending }?.rememberConfirmation(pending = true) }   // 1.1.1 audit B8

    /** The record and reason a "send anyway" ask answers, read when the ask appears: hand it back with the answer. */
    fun askKey(): String? = session?.let { it.confirmationKey(pending = it.sendPending) }

    // Held send (#65 4a). The state is HeldSendMachine's; this only saves the question and asks it again.

    /**
     * SendPrep.HOLD_UNTIL_DOWNLOADED: the question is saved in the chat with NO reply row and nothing is sent. The machine
     * remembers it waits for [modelID]. False (nothing held) when a turn is live or there is nothing to send; the composer
     * then keeps its draft.
     */
    fun hold(prompt: String, modelID: String, images: List<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded> = emptyList()): Boolean {
        val machine = heldSends ?: return false
        val tid = threadId ?: return false
        if ((prompt.isBlank() && images.isEmpty()) || _state.value.isStreaming || sendWaiting) return false
        // UNREADABLE: holding is refused — the draft stays in the composer, under the neutral line (heldLine)
        if (machine.unreadable) return false
        // a deleted chat, or a store that failed to open (the in-memory stand-in): nothing is held (its release would never run)
        if (deleted() || machine.standIn) return false
        // A question's id is its millisecond (MessageIds.question): two holds in one millisecond would share an id (and a row).
        // Each held question takes a time after the chat's last message, as two sends never can share one.
        // ...and, as send does, an id no row of the chat already has (#65 lows2): a send's id stamp can run ahead of its time
        // (MessageIds.stamp), so a time no row has can still be an id one has — the hold's write would overwrite that row.
        // ...nor the millisecond of a reply a-<at> (#65 lows3): a Think Harder reply's question kept its own id, so m-<at> is
        // free beside it, and a hold written there read that reply as its answer (the pair by id) — never released.
        var at = monotonicNow()
        while (_state.value.messages.any { it.id == ai.teemoon.chat.MessageIds.question(at) || ai.teemoon.chat.MessageIds.stampOfReply(it.id) == at || it.createdAtMs == at }) at++
        val id = ai.teemoon.chat.MessageIds.question(at)
        val shownImages = shownPhotos(id, images)
        // F3: the phone-only mark is committed FIRST (AppState writes the key with commit()), then the row: a kill between them
        // leaves a mark with no question (dropped on the next read), never a question with no mark. A mark that could not be
        // written holds nothing: no row, the draft stays in the composer (review of the pin-refusal round, item 6).
        if (!machine.hold(id, tid, modelID)) return false
        _state.update { it.copy(messages = it.messages + ChatMessage("user", prompt, id = id, createdAtMs = at, images = shownImages), error = null, lastError = null, notice = null, noticeModel = null) }
        store { r, t ->
            photosStored(id, shownImages, r.replaceQuestion(emptyList(), MessageEntity(id = id, threadId = t, role = "user", content = prompt, timestamp = at), asStored(images)).photos)
        }
        return true
    }

    /**
     * The held question to ask now, at most once (HeldSendMachine.release): the active model is the one it waits for and
     * its file is on the phone. The caller asks it through the ordinary retry and its gate ([retryHeld]).
     */
    fun takeHeldRelease(activeModelID: String?, downloading: Boolean = false, installed: (String) -> Boolean): ai.teemoon.chat.HeldSendMachine.Release? {
        val tid = threadId ?: return null
        // rule 1: the screen's [activeModelID] is its composition's; the active place is read here as well, and must agree
        if (activeModelID == null || provider()?.localModelID != activeModelID) return null
        if (deleted()) return null
        // UNREADABLE: no release (iOS released one question after every turn when only half its state read)
        if (heldUnreadable) return null
        // rule 4: never beside a live turn — this chat's, a stopping one's, or any other chat's (stopping ones too: turnLive)
        val live = turnLive() || anyTurnLive()
        return heldSends?.release(tid, activeModelID, installed, exists = { id -> _state.value.messages.any { it.id == id && it.role == "user" } }, anyTurnLive = live,
            downloading = downloading, answered = ::hasCompletedReply)?.also { r -> heldReleased = r }
    }

    /** [rows]' ids, and the reply rows of the turns that asked those questions (the store may hold them, the transcript not). */
    private fun turnRows(rows: List<ChatMessage>): Set<String> {
        val ids = rows.mapTo(LinkedHashSet()) { it.id }
        replyRows.values.filter { it.questionId != null && it.questionId in ids }.mapTo(ids) { it.rowId }
        rows.forEach { m -> rowsOwed[m.id]?.let(ids::addAll) }
        return ids
    }
    /** The rows a retry takes out in its question's write, by the new question's id, until that write lands: if it failed, the next retry takes them. */
    private val rowsOwed = HashMap<String, List<String>>()

    /**
     * The wall clock, never before the chat's newest message: a send's and a hold's time (a clock that steps back moves
     * nothing back — the held-send rules read "after" by these stamps). Capped (#65 lows, 2026-12-19): a message stamped
     * more than [STAMP_AHEAD_CAP_MS] ahead of the wall clock (a clock that was set far forward, then fixed) is not a
     * "previous" to follow — following it dragged every later stamp of the chat ahead of real time, for good. Stamps within
     * the cap are still followed, and no two stamps of the chat are ever the same (a question's id is its millisecond).
     */
    private fun monotonicNow(): Long {
        val wall = now()
        val stamps = _state.value.messages.mapTo(HashSet()) { it.createdAtMs }
        val previous = stamps.filter { it - wall <= STAMP_AHEAD_CAP_MS }.maxOrNull() ?: 0L
        var at = maxOf(wall, previous + 1)
        while (at in stamps) at++
        return at
    }

    /**
     * [questionId] already has a completed reply in the chat (a non-blank reply after it, before the next question, not cut
     * off, stopped or failed): a hold of it whose end could not be written is never released again (the maintainer's call,
     * 2026-12-19) — the phone answered it.
     */
    private fun hasCompletedReply(questionId: String): Boolean {
        if (_state.value.messages.none { it.id == questionId }) return false
        // its OWN replies, paired by id (#65 lows2, LOW-2): a cloud reply that sorts after a held question never answers it
        return ownReplies(questionId).any(::completedReply)
    }

    /**
     * This chat has a turn running: streaming, or stopped but its job still finishing its read (the stop window). Rule 4 asks
     * it of every open chat (AppState.openChats): `isStreaming` alone missed another chat's stopping turn, and a release
     * started beside it (pm's per-chat audit, 2026-12-18, the iOS class "a release starting while an older turn is live").
     */
    fun turnLive(): Boolean = _state.value.isStreaming || sendWaiting || job?.isCompleted == false

    /** Rule 4 across chats (MainActivity): this chat's turn counts for another chat only while it streams or winds down. */

    /** The release [takeHeldRelease] handed out and [retryHeld] has not asked yet (memory only, as RELEASING is). */
    private var heldReleased: ai.teemoon.chat.HeldSendMachine.Release? = null
    /**
     * The phone route of the one send [retryHeld] or a phone-only retry starts: [modelID] the turn checks its provider against
     * (rule 1); [from] the question as held (the retry re-saves it under a new id, and the phone's answer answers both);
     * [answers] what a completed turn answers besides (a release: its whole hold); [place] the phone place a phone-only
     * question's own retry goes to (null: the active one, which must be [modelID]). [send] takes it as it starts.
     */
    data class HeldRoute(val modelID: String, val from: String, val answers: Set<String>, val place: Provider?)
    private var heldRoute: HeldRoute? = null

    /**
     * Asks a released held question: the ordinary retry (iOS ChatView.releaseHeldQuestion → retry(from:)), at most once
     * per release. The turn checks the place it reads is still the held phone model (rule 1, in [send]); a send that
     * doesn't start — its message gone, a refusal before the turn — settles, so "is ready — sending" goes (rule 5).
     */
    fun retryHeld(messageID: String) {
        val release = heldReleased?.takeIf { it.messageID == messageID } ?: return
        heldReleased = null
        // a release already taken never asks again a question a completed turn just carried (it is kept on the phone)
        if (threadId?.let { heldSends?.keptOnPhone(it) }.orEmpty().contains(messageID)) return heldSettled()
        val question = _state.value.messages.firstOrNull { it.id == messageID && it.role == "user" } ?: return heldSettled()
        // rule 1, before the retry drops anything: a place that moved since the release keeps the hold, and no alert
        if (provider()?.localModelID != release.modelID) { threadId?.let { heldSends?.unrelease(it) }; return }
        heldRoute = HeldRoute(release.modelID, release.messageID, release.messageIDs.toSet(), place = null)
        // F5: a question that is not the chat's last (a later one waits for another model) moves to the end: a retry from it
        // would delete the later question, and its reply would sit above a question still waiting.
        val last = _state.value.messages.lastOrNull()?.id == question.id
        // the send takes the route as it starts (send reads it first, before its stop window), so this only clears one unread
        try { retry(from = question, moveToEnd = !last) } finally { heldRoute = null }
        // F4 (security review of the phone-only round): a refusal before the turn (photos the phone model can't see; a turn that would not
        // begin) sent nothing and settled silently — the question vanished from the hold. It ENDS (gated): the not-sent line.
        if (!_state.value.isStreaming && threadId?.let { heldSends?.isReleasing(it) } == true) heldGated()
    }

    /**
     * The release's gate (was ChatScreen's `when`; security review of the phone-only round, F3): READY asks it; the download gate or no
     * place puts the hold back ([heldUnrelease], no alert: the user sent nothing just now); any other gate ENDS it
     * ([heldGated]: never sent by itself) and raises NO alert (pm, 2026-12-18, as iOS): the alert's "send anyway" is the
     * ordinary retry, which asks the chat's newest question — not necessarily this one. The not-sent row keeps its own
     * "retry on <model>", which takes the phone model's checks (retryPrep).
     */
    fun routeHeldRelease(release: ai.teemoon.chat.HeldSendMachine.Release, prep: ai.teemoon.chat.SendPrep) = when (prep) {
        ai.teemoon.chat.SendPrep.READY -> retryHeld(release.messageID)
        ai.teemoon.chat.SendPrep.BLOCKED_DOWNLOADING, ai.teemoon.chat.SendPrep.HOLD_UNTIL_DOWNLOADED, ai.teemoon.chat.SendPrep.BLOCKED_NO_PROVIDER -> heldUnrelease()
        else -> heldGated()
    }

    /**
     * #65 4a rule 3: the chat's hold ended with its download (cancelled, failed, its file deleted): the question shows as
     * not sent, with the ordinary retry on it (the error line under the transcript, the retry on the last question).
     * Copy: FirstRunCopy.STOPPED, the first-run card's own words for a stopped download.
     */
    fun showEndedHold() {
        val tid = threadId ?: return
        val ended = heldSends?.ended(tid) ?: return
        val s = _state.value
        if (s.isStreaming || s.error != null || s.lastError != null) return
        // the line sits with the retry on the chat's last question (retryTarget): only when that IS the ended hold's; any other
        // not-sent question shows on its own row, with its own retry
        val last = s.messages.lastOrNull { it.role == "user" }?.id ?: return
        if (last !in ended.messageIDs) return
        // a trust gate or a refusal ended it (heldGated): "the download stopped." would not be true — the neutral line (item c).
        // Item 6: neither is it for a model that can never run on this phone — the neutral line, and the row's "remove".
        _state.update { it.copy(error = when {
            !phoneCanRun(ended.modelID) -> ai.teemoon.chat.HeldSendMachine.Copy.CANNOT_RUN
            ended.gated -> ai.teemoon.chat.HeldSendMachine.Copy.NOT_SENT
            else -> FirstRunCopy.STOPPED
        }) }
    }

    /** The released turn ended, or never started: the "sending" line goes. */
    fun heldSettled() { heldReleased = null; threadId?.let { heldSends?.settled(it) } }

    /** The release met the download gate, or found no place: nothing was asked, and the hold waits again (HeldSendMachine.unrelease). */
    fun heldUnrelease() { heldReleased = null; threadId?.let { heldSends?.unrelease(it) } }

    /** The release met a trust gate: the hold ENDS (gated) — never sent by itself; the gate asks, or the user retries. */
    fun heldGated() { heldReleased = null; threadId?.let { heldSends?.endRelease(it) } }

    /** "sends when gemma is ready · 37%" (only while [activeModelID] is the held model) / "gemma is ready — sending", or null. */
    fun heldLine(fraction: Double?, activeModelID: String? = provider()?.localModelID): String? = if (heldUnreadable) ai.teemoon.chat.HeldSendMachine.Copy.UNREADABLE else threadId?.let { tid ->
        heldSends?.line(tid, fraction, activeModelID) { id -> ai.teemoon.chat.HeldSendMachine.shortName(ai.teemoon.providers.LocalModelCatalog.model(id)?.displayName) }
    }

    fun heldReleasing(): Boolean = threadId?.let { heldSends?.isReleasing(it) } ?: false

    /**
     * The machine's revision, app-wide (HeldSendMachine.revisions): the release check and the held line re-read on every
     * hold change in any chat, a download that ended its hold, and every turn's end (rule 4).
     */
    val heldRevision: StateFlow<Int> = heldSends?.revisions ?: MutableStateFlow(0).asStateFlow()


    /** iOS ChatView.retry(from:): drop the question and everything after it, then ask it again. */
    private fun retry(from: ChatMessage, acceptedDegrade: Boolean = false, downgradeAskShown: Boolean = false, effort: ReasoningEffort = ReasoningEffort.CHAT_DEFAULT, askedKey: String? = null,
                      /** A held release whose question is not the chat's last (F5): only that question is re-saved, at the end, asked now. */
                      moveToEnd: Boolean = false) {
        // (a send waiting out a stopped turn is the next turn: checked before anything is taken out of the transcript)
        if (_state.value.isStreaming || sendWaiting || deleted()) return
        // UNREADABLE: no re-ask of a stored question (send refuses it too); no control offers one, so nothing is silently dropped
        if (heldUnreadable) return
        // The user's own retry of a phone-only question stays on the phone (the maintainer's call, 2026-12-18, both apps;
        // iOS port pending (1.2.2)): it goes only to the phone model it was asked of, with no tools, whatever place is active;
        // that model missing or still downloading, the question is held for it again. The release's own retry has its model.
        val tid = threadId
        val phoneModel = if (heldRoute == null && tid != null) heldSends?.phoneModel(tid, from.id) else null
        if (phoneModel != null && tid != null) {
            val machine = heldSends ?: return
            val phone = phonePlace(phoneModel)
            if (phone == null) {
                // holding is off: nothing waits for the model. The question stays not sent, and the line says why.
                if (!machine.mayHold) { _state.update { it.copy(error = null, lastError = null, notice = notReady(phoneModel), noticeModel = null) }; return }
                // held for it again; a hold that can't be written leaves it not sent, and says so (L2)
                val held = machine.held(tid, phoneModel)?.messageIDs?.contains(from.id) == true || machine.hold(from.id, tid, phoneModel)
                _state.update { it.copy(error = null, lastError = null, notice = if (held) null else GATE_SAVE_FAILED, noticeModel = null) }
                return
            }
            // a waiting hold that can't be taken down: the retry does not ask (it would be released again after it; L2)
            if (!machine.asking(tid, phoneModel)) { _state.update { it.copy(notice = GATE_SAVE_FAILED, noticeModel = null) }; return }
            heldRoute = HeldRoute(phoneModel, from.id, setOf(from.id), phone)
            try { retry(from, acceptedDegrade, downgradeAskShown, effort, askedKey, moveToEnd = moveToEnd || laterQuestion(from)) }
            finally { heldRoute = null }
            return
        }
        // No place: keep the question and say why. Dropping it first and letting send() find no place deleted it from
        // the transcript and the store with nothing sent and nothing shown (the local audit's re-run, 2026-10-13).
        val target = heldRoute?.place ?: provider()
        if (target == null) { _state.update { it.copy(needsPlace = true) }; return }
        if (target.model.isBlank()) { _state.update { it.copy(needsModel = true) }; return }
        val index = _state.value.messages.indexOfFirst { it.id == from.id }
        if (index < 0) return
        // A not-sent question with a later question after it (iOS lost a later cloud exchange this way): it moves to the end,
        // restamped, and nothing after it is replaced.
        if (!moveToEnd && effort != ReasoningEffort.THINK_HARDER && laterQuestion(from)) return retry(from, acceptedDegrade, downgradeAskShown, effort, askedKey, moveToEnd = true)
        if (effort == ReasoningEffort.THINK_HARDER) {
            // The old reply stays until the new one lands (ReplySupersession), and its question with it: asked again
            // now, restamped only when the new reply is saved. Build 50 deleted both first, so a failure or a stop
            // left the question with no answer.
            _state.update { it.copy(error = null, lastError = null) }
            send(from.text, acceptedDegrade, downgradeAskShown, effort = effort, reasking = from, superseded = ownReplies(from.id).map { it.id }.toSet(), askedKey = askedKey)
            return
        }
        // The question's photos go with it (issue #70): the held store write deletes the question and saves it again, and
        // its attachment rows cascade with the old row and their files are swept. Re-sent with `from.text` alone, a question
        // asked with photos came back as text only — gone from the transcript, the store and the disk, and not sent either.
        // Their bytes are read now, before anything is deleted, and saved again under the re-saved question, in order. A
        // photo whose file can no longer be read has nothing to carry: it was already showing as missing.
        // One not stored yet is read from memory ([bytesOf]): never a silent retry of the text alone.
        val photos = from.images.mapNotNull { ci -> bytesOf(ci)?.let { ai.teemoon.app.imaging.ImageDecodeFrame.Decoded(ci.mime, ci.width, ci.height, it, ci.thumbnail) } }
        // IMAGES.md §4, checked here and not only in send(): refuse BEFORE anything is deleted (iOS found the same: a retry
        // to a model that can't see images dropped the old reply, then refused). send()'s refusal returns after the
        // transcript below has dropped the question and its reply, and before any undo is armed, so the chat would show
        // neither until it reloaded. A place that cannot see the photos refuses here, with the turn as it was.
        if (photos.isNotEmpty() && !canSeeImages(target)) { _state.update { it.copy(imageRefusal = ai.teemoon.app.imaging.CantSeeRoute.REFUSED) }; return }
        if (moveToEnd) {
            val before = _state.value.messages
            // the question and its own reply, if it has one (a phone turn cut off or failed): the retry replaces that reply, as
            // any retry does, and nothing of a later exchange
            // (its own by id, #65 lows2: never another question's reply that sorts after it)
            val own = listOf(from) + ownReplies(from.id, before)
            val ownIds = own.mapTo(HashSet()) { it.id }
            val offers = generation.offerByMessageID.filterKeys { it in ownIds }
            generation.offerByMessageID.keys.removeAll(ownIds)
            _state.update { it.copy(messages = before.filter { m -> m.id !in ownIds }, offers = generation.offerByMessageID.toMap(), error = null) }
            val was = RetriedTurn.of(before, own, offers)
            if (!send(from.text, acceptedDegrade, downgradeAskShown, effort = effort, askedAtMs = null, retried = true, images = photos,
                    clearStoredIds = turnRows(own).toList(), replacing = was, askedKey = askedKey, keptSealed = from.isE2EE, keptMark = from.sentBeforeConfirmed)) putBack(was)
            return
        }
        // Delete all messages from the question on, and ask it again.
        val before = _state.value.messages
        // the question and its own replies, paired by id (#65 lows2, LOW-2): a reply of another question that sorts after it stays
        val taken = listOf(from) + ownReplies(from.id, before)
        val takenIds = taken.mapTo(HashSet()) { it.id }
        val kept = before.filter { it.id !in takenIds }
        // exactly the rows it takes out — the transcript's, and the reply rows of those questions' own turns, which the store
        // can hold while the transcript does not (a failed turn's empty row). Never a time range (M-A).
        val dropped = turnRows(taken)
        val replacing = RetriedTurn.of(before, taken, generation.offerByMessageID.filterKeys { it in dropped })
        generation.offerByMessageID.keys.removeAll(dropped)
        _state.update { it.copy(messages = kept, offers = generation.offerByMessageID.toMap(), error = null) }
        // One step, not check-then-act (A2): the send starts now (or waits out a stopping turn) and its own store write
        // deletes the old turns before saving the question again. Deleting first in a coroutine of its own let a send
        // that then refused to begin leave the question gone.
        // A plain retry keeps the time the question was first sent; Think Harder asks again now (restampIfReasked).
        // One refused before it began (send returned false) leaves the transcript as it was.
        if (!send(from.text, acceptedDegrade, downgradeAskShown, effort = effort, askedAtMs = if (effort == ReasoningEffort.THINK_HARDER) null else from.createdAtMs, retried = true,
            // exactly the rows it took out of the transcript — never a time range, which a clock that stepped back makes reach a
            // held question (M-A): its row and its mark would go while the transcript still shows it
            images = photos, clearStoredIds = dropped.toList(), replacing = replacing, askedKey = askedKey, keptSealed = from.isE2EE, keptMark = from.sentBeforeConfirmed)) putBack(replacing)
    }

    /**
     * Every write of [_state] is an atomic update over the value it replaces. The stream calls back from the transport's
     * thread (OpenAiTransport's IO loop, the on-device engine's own) while the main thread writes the same state — stop,
     * retry, an edit; a `_state.value = _state.value.copy(…)` read on one thread and written after the other's write
     * dropped that write. iOS's ChatViewModel is @MainActor and has no such interleaving.
     */
    private fun replaceStreamingText(text: String, swapped: ReplySupersession? = null) {
        if (swapped != null) generation.superseding = swapped
        val at = now()
        _state.update { s ->
            NavTrace.count("stream.received", text.length.toLong())   // reveal lag, source side (StreamLagMetric)
            val last = s.messages.lastOrNull() ?: return@update s
            // "thought for Ns" is stamped when the answer begins — turn start → `</think>`, the start the activity chip
            // counts from — so the disclosure and the chip read one clock. It read Message.generatingTime, null until
            // the turn ended: "thinking... 0s" beside a chip at 2s, then "thought for 0s", then the WHOLE turn at the
            // hand-off (ThinkingTimeTest).
            val thought = last.generatingTimeMs ?: s.turnStartedAtMs?.takeIf { last.streaming && text.contains("</think>") }?.let { elapsedSince(it, at) }
            s.copy(messages = s.messages.dropLast(1) + last.copy(text = text, generatingTimeMs = thought), superseding = swapped ?: s.superseding)
        }
    }

    private fun setSuperseding(value: ReplySupersession) {
        generation.superseding = value
        _state.update { it.copy(superseding = value) }
    }

    /** `.replace`: the old reply leaves the transcript and the question takes [askedAt] ([restampIfReasked]) — cleared only now, or the old reply shows for a frame. */
    private fun land(oldIds: Set<String>, questionId: String, askedAt: Long) {
        generation.superseding = ReplySupersession()
        generation.offerByMessageID.keys.removeAll(oldIds)
        _state.update { s -> s.copy(
            messages = s.messages.filter { it.id !in oldIds }.map { if (it.id == questionId) it.copy(createdAtMs = askedAt) else it },
            superseding = ReplySupersession(), offers = generation.offerByMessageID.toMap()) }
    }

    /** `.restore`: the old reply as it was; the new one's row, partial or empty, goes. */
    private fun restoreSuperseded() {
        val s = generation.superseding
        if (!s.isActive) return
        generation.superseding = ReplySupersession()
        _state.update { st ->
            val lastOld = st.messages.indexOfLast { it.id in s.replyIDs }
            st.copy(messages = if (lastOld >= 0) st.messages.take(lastOld + 1) else st.messages, superseding = ReplySupersession())
        }
    }

    private fun settle() {
        val now = now()
        _state.update { s ->
            val msgs = s.messages.toMutableList()
            val elapsed = s.turnStartedAtMs?.let { elapsedSince(it, now) }
            // iOS has no reply row until there is output (ChatViewModel.swift: the message is appended only when `output`
            // is non-empty); the placeholder here exists so the activity chip has a row to live in. A turn that ends with
            // nothing in it — a failure before the first token, an empty reply — must take the row with it: left behind,
            // it is a blank line's worth of padding between the prompt and the error card, it counts as "a reply" for the
            // transcript's phase-A reserve so the settle never pins the card into view, and it was never persisted anyway
            // (Pixel 10 Pro, 2026-09-17: the Brave 422 card a screen-height under its prompt).
            // A row that carries a marker stays: its marker is what the turn left (reply-markers).
            if (msgs.lastOrNull()?.let { it.role == "assistant" && it.text.isBlank() && it.marker == null } == true) msgs.removeAt(msgs.lastIndex)
            // Only the turn's own row takes the elapsed time: after a Think Harder restore the last row is the old reply.
            msgs.lastOrNull()?.let { msgs[msgs.lastIndex] = it.copy(streaming = false, generatingTimeMs = if (it.streaming) it.generatingTimeMs ?: elapsed else it.generatingTimeMs) }
            s.copy(messages = msgs, isStreaming = false, isReplyFinished = false, thinkHarderLevel = null, waitingForVerification = false, awaitingModel = false, waitingOn = null, providerBusy = false, isExecutingTools = false, turnStartedAtMs = null, turnOnDevice = false)
        }
    }

    companion object {
        /**
         * The offer card's key arrived while another place is current (audit L2): nothing was re-asked, the question
         * stands, and its retry glyph asks it of the place showing now — the user's own tap choosing it.
         */
        const val SEARCH_RETRY_NOT_SENT = "not sent · retry"
    }
}

/**
 * A retry's turn as it was (reply-machine.json 0.6.2): the chat to go back to, the replies it would replace, and whether
 * one of them is worth keeping — the kit's `restorable`: it has content and its status is not interrupted, failed or
 * decryptFailed.
 */
/**
 * Think Harder asks again NOW, so its time note says so; a plain retry keeps the time the question was first sent. A sealed question
 * keeps its send time: the incident exposure filter reads it (isE2EE + timestamp), and there is no other stored copy of when it went
 * out sealed (iOS ChatViewModel.restampIfReasked (iOS v1.3.0), audit 1.2.0 LOW 2026-12-09). Returns the question's stored time.
 */
internal fun restampIfReasked(question: ChatMessage, effort: ReasoningEffort, nowMs: Long): Long =
    if (effort == ReasoningEffort.THINK_HARDER && !question.isE2EE) nowMs else question.createdAtMs

class RetriedTurn(val messages: List<ChatMessage>, val offers: Map<String, String>, val replyIds: List<String>, val restorable: Boolean) {
    companion object {
        private val NOT_RESTORABLE = setOf(ai.teemoon.chat.ReplyStatus.INTERRUPTED, ai.teemoon.chat.ReplyStatus.FAILED, ai.teemoon.chat.ReplyStatus.DECRYPT_FAILED)
        fun of(chat: List<ChatMessage>, replaced: List<ChatMessage>, offers: Map<String, String>): RetriedTurn {
            val replies = replaced.filter { it.role == "assistant" && it.toolCall == null }
            return RetriedTurn(chat, offers, replies.map { it.id }, replies.any { m ->
                m.text.isNotBlank() && (ai.teemoon.chat.ReplyStatus.fromRaw(m.status) ?: ai.teemoon.chat.ReplyStatus.COMPLETE) !in NOT_RESTORABLE })
        }
    }
}

/** A title request may go, sealed with [tee]; null for a place that attests nothing ([ChatViewModel.requestTitleIfDue]). */
private class TitleClear(val tee: TeeContext?)

/**
 * Counts every request a turn hands to the wire ([GenerationTransport.runTurn], both forms), for "provably sent nothing". [next] says
 * which context the request is sealed with, or throws: a later round may be sealed with another record than the first ([make] then
 * builds the transport for it). A request sent once more because its effort field was refused is a later request like any other ([Resend]).
 */
private class CountingTransport(private var sealing: TeeContext?, private val make: (TeeContext?) -> GenerationTransport, private val next: suspend () -> TeeContext?) : GenerationTransport {
    private var inner = make(sealing)
    private val again = ai.teemoon.inference.Resend { counted() }
    private suspend fun counted(): GenerationTransport = adopted(next())
    private fun adopted(context: TeeContext?): GenerationTransport {
        if (context !== sealing) { sealing = context; inner = make(context) }
        return inner
    }

    /** The turn owner's part in a try after "busy" (BusyRetry). */
    interface Busy {
        /** How long to wait before the next try; null when there is none. */
        fun waitMs(error: LlmError, tried: Int, waitedMs: Long): Long?
        /** Waits [ms]; throws when the turn may not go on. */
        suspend fun hold(ms: Long)
        /** Reads everything again and says which context the try is sealed with, or throws. */
        suspend fun next(): TeeContext?
        /** An answer came, or none will. */
        fun over()
    }
    var busy: Busy? = null
    private var tried = 0
    private var waitedMs = 0L

    /** One request, and after "busy" the same one again, each from [run] anew: built, sealed and handed over like the first. */
    private suspend fun sent(run: suspend (GenerationTransport) -> ai.teemoon.inference.TurnResult): ai.teemoon.inference.TurnResult {
        var on = counted()
        try {
            while (true) {
                try { return run(on) } catch (e: LlmError) {
                    val wait = busy?.waitMs(e, tried, waitedMs) ?: throw e
                    tried++; waitedMs += wait
                    busy!!.hold(wait)
                    on = adopted(busy!!.next())
                }
            }
        } finally { busy?.over() }
    }

    override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<ai.teemoon.inference.Tool>, onPartial: (String) -> Unit): ai.teemoon.inference.TurnResult =
        kotlinx.coroutines.withContext(again) { sent { it.runTurn(messages, includeTools, tools, onPartial) } }
    override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<ai.teemoon.inference.Tool>, onResponse: () -> Unit, onPartial: (String) -> Unit): ai.teemoon.inference.TurnResult =
        kotlinx.coroutines.withContext(again) { sent { it.runTurn(messages, includeTools, tools, { busy?.over(); onResponse() }, onPartial) } }
}

/** How often the wait for a busy near.ai looks whether its place still stands: a switch ends it within this. */
private const val BUSY_LOOK_MS = 250L

/** F1: a confirmed "send anyway" while another chat's turn runs (never waits). PENDING: the maintainer's wording. */
internal const val BUSY_NOTHING_SENT = "another chat is still answering, so this wasn't sent. retry it when that one's done."
/**
 * The gate save could not be written: truly nothing was sent (fails closed), so "not sent" is honest. ONE string for both
 * apps; the wording is final (the maintainer's call, 2026-12-26).
 */
internal const val GATE_SAVE_FAILED = "not sent · couldn't save chat · retry"
/** A turn stopped between two rounds for anything but a hard failure or a rejected key. An earlier request left, so never "couldn't lock this message". */
internal const val ROUND_STOPPED = "end-to-end encryption unavailable"
internal const val UNSEALED_SEND_REFUSED = "end-to-end encryption couldn't be set up, so nothing was sent. try again. if it keeps happening, re-verify from the lock icon."

/** Nothing went out: the turn was refused before the wire, and [refusal] is the card's whole message. */
internal open class RefusedBeforeTheWire(val refusal: String) : Exception(refusal)

/**
 * A turn stopped between two of its requests ([ChatViewModel.send]'s roundGate): an earlier request left, so this is never a
 * [RefusedBeforeTheWire]. [refusal] is the hard block's message.
 */
internal class StoppedBetweenRounds(val refusal: String) : Exception(refusal)

/** Nothing went out because the user declined the still-checking question: no card (the kit shows one only on gateRefused). */
internal class DeclinedBeforeTheWire(refusal: String) : RefusedBeforeTheWire(refusal)

/**
 * The gate, re-read AFTER `prepareTurn` settled the refresh it may have started (iOS ChatViewModel.postPrepareRefusal,
 * 9f4aa84). A hard block never proceeds; a soft degrade proceeds only if the user already chose "send anyway"
 * ([acceptedDegrade]); a verdict still pending is not a pass. Returns the refusal to show, or null to proceed.
 */
/** The chat's gate after prepareTurn (iOS ChatViewModel.PostPrepare). */
sealed interface PostPrepare {
    data object Proceed : PostPrepare
    data object ConfirmPending : PostPrepare
    data class Refuse(val refusal: String) : PostPrepare
}

/**
 * Verdicts still pending at the settle timeout ask instead of refusing, but only when the message would go out sealed
 * (near-send-gate-rule, the maintainer 2026-11-06; iOS postPrepare); evidence still blocks, and with no peer it refuses as before.
 */
fun postPrepare(policy: TrustSendPolicy, acceptedDegrade: Boolean, verdictsPending: Boolean, sealed: Boolean, framing: ai.teemoon.confidential.BlockFraming? = null): PostPrepare {
    val refusal = postPrepareRefusal(policy, acceptedDegrade, verdictsPending, framing) ?: return PostPrepare.Proceed
    if (verdictsPending && policy != TrustSendPolicy.BLOCK && sealed) return if (acceptedDegrade) PostPrepare.Proceed else PostPrepare.ConfirmPending
    return PostPrepare.Refuse(refusal)
}

/**
 * Whether the screen asks the still-checking question: only while the policy is not BLOCK. A hard verdict that lands
 * while it is up turns it into the hard choices (iOS's alert), read live, not from the gate the screen captured. Once nothing is
 * [checking] any more the question is the ordinary one for what the checks ended on.
 */
fun asksStillChecking(pendingAsk: Boolean, policy: TrustSendPolicy, checking: Boolean = true): Boolean = pendingAsk && checking && policy != TrustSendPolicy.BLOCK

/**
 * Whether a trust question the composer's or a retry's own tap raised ([gate]) is over: the check ended green ([clean]). Its message never left, and one more tap sends
 * it. Not while a check runs: the policy reads "allow" then too, and a question raised as the check before it failed was closed by that, so a tap on send showed nothing
 * (2026-12-24). [askUp]: a waiting turn's question, which ends by the turn's own rule.
 */
fun questionIsOver(gate: ai.teemoon.chat.SendPrep?, clean: Boolean, askUp: Boolean): Boolean =
    (gate == ai.teemoon.chat.SendPrep.CONFIRM_E2EE || gate == ai.teemoon.chat.SendPrep.BLOCKED_E2EE) && !askUp && clean

/**
 * Whether the ask drawn NOW is the tier-downgrade ask (1.1.1 audit cut review item 1, reverse case): the alert redraws live
 * when a verdict lands, so this is computed in the composition that draws the ask, never remembered from when it was
 * raised. Still-checking is drawn in its place while [askingStillChecking]; any other ask reads false. False while the
 * downgrade ask shows costs one extra tap; true on another ask would let its "send anyway" accept the downgrade.
 */
fun downgradeAskOnScreen(askingStillChecking: Boolean, askIsTierDowngrade: Boolean): Boolean = !askingStillChecking && askIsTierDowngrade

/**
 * [framing] (ConfidentialSession.blockFraming; backlog #108 round 3, kit sendgate 0.9.10, Android audit M1): a block that lands while the
 * message is prepared is worded as every other surface words it. An unconfirmed block never says "verification failed" (iOS
 * ChatViewModel.postPrepareRefusal (iOS v1.3.0), as handoff/108/108-android.md gives it; DRAFT); one found while the read scope is in flight
 * says verification is still running. It refuses all the same.
 */
fun postPrepareRefusal(policy: TrustSendPolicy, acceptedDegrade: Boolean, verdictsPending: Boolean, framing: ai.teemoon.confidential.BlockFraming? = null): String? = when {
    // round 5 (iOS postPrepareRefusal): a block on a model that can't be checked again says its own line
    policy == TrustSendPolicy.BLOCK && framing == ai.teemoon.confidential.BlockFraming.CANNOT_RECHECK -> "${ai.teemoon.confidential.TrustScopeText.UnboundRunning.CANNOT_RECHECK_REASON} nothing was sent."
    policy == TrustSendPolicy.BLOCK && framing == ai.teemoon.confidential.BlockFraming.UNCONFIRMED -> ai.teemoon.confidential.TrustScopeText.UnboundRunning.POST_PREPARE_REFUSAL
    policy == TrustSendPolicy.BLOCK && framing == ai.teemoon.confidential.BlockFraming.CHECKING -> ai.teemoon.confidential.TrustScopeText.UnboundRunning.CHECKING_POST_PREPARE_REFUSAL
    // no evidence blocks this one: a check couldn't finish, the list or the read node didn't answer, or near.ai refused the key (no framing at all)
    policy == TrustSendPolicy.BLOCK && framing != ai.teemoon.confidential.BlockFraming.FAILED -> COULDNT_CHECK_REFUSAL
    policy == TrustSendPolicy.BLOCK -> "verification failed while preparing this message, so nothing was sent. re-verify from the lock icon."
    policy == TrustSendPolicy.CONFIRM && !acceptedDegrade -> "verification changed while preparing this message, so nothing was sent. send again to review it."
    verdictsPending -> "verification is still running, so nothing was sent. try again in a moment."
    else -> null
}

/** The refusal for a block without evidence. Never "verification failed": nothing did. DRAFT (2026-12-24): the wording waits for the maintainer; the iPhone's is the same. */
const val COULDNT_CHECK_REFUSAL = "teemoon couldn't finish its check, so nothing was sent. tap the lock icon to check again."

/**
 * Whether this turn must be refused because the provider promised attestation +
 * E2EE but no peer could be established — the transport would run with a nil
 * codec and send PLAINTEXT under that promise. Pure so the regression tests
 * can pin the decision. Non-attested providers (peer legitimately absent) are
 * unaffected. (ChatViewModel.mustRefuseUnsealedSend on iOS.)
 */
fun mustRefuseUnsealedSend(provider: Provider, teeContext: TeeContext?): Boolean =
    ProviderCapability.ATTESTATION in provider.capabilities && teeContext?.e2eePeer == null

/** How far ahead of the wall clock a message's stamp may be and still be followed by the next send's (monotonicNow). */
internal const val STAMP_AHEAD_CAP_MS = 60 * 60 * 1000L

/**
 * A turn's elapsed time, never negative (#65 lows, 2026-12-19): the wall clock can step back mid-turn, and a negative
 * "thought for" / generating time was saved with the reply.
 */
internal fun elapsedSince(startMs: Long, nowMs: Long): Long = (nowMs - startMs).coerceAtLeast(0L)
