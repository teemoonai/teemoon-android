// ports: teemoon/Inference/ChatGeneration.swift (iOS v1.3.0; the per-turn state; generate()'s prologue and epilogue),
//        teemoon/Inference/ChatGeneration+SearchOffer.swift (iOS v1.3.0; iOS fix/121-offline-brave-card, unmerged),
//        teemoon/Inference/ChatGeneration+Stream.swift (iOS v1.3.0; the callback folds; the model factory is GenerationEngine's transport seam),
//        teemoon/Inference/ChatGeneration+Transcript.swift (iOS v1.3.0),
//        teemoon/Inference/LastRequestDebugInfo.swift (iOS v1.3.0; LastRequestDebugInfo; ToolCallRecord is in :inference)
//        teemoon/Inference/GenerationTransport.swift (iOS v1.3.0) — PromptBudget lives in :inference (GenerationReport.kt)
//
// The generation STATE, pure. iOS keeps the stream loop in this class; here
// the loop is GenerationEngine (so there is one loop to keep in step with the
// Swift, not two) and ChatViewModel drives it, folding every callback through
// the methods below. Nothing here touches the network or the UI.
package ai.teemoon.app

import ai.teemoon.confidential.ResponseVerification
import ai.teemoon.inference.BraveWebSearchTool
import ai.teemoon.inference.ConversationReuse
import ai.teemoon.inference.GroundingBudget
import ai.teemoon.inference.GroundingSource
import ai.teemoon.inference.LlmError
import ai.teemoon.inference.PromptBudget
import ai.teemoon.inference.RequestResult
import ai.teemoon.inference.Tool
import ai.teemoon.inference.WebSearchOfferTool
import ai.teemoon.inference.ToolCallRecord
import ai.teemoon.inference.TurnPhase
import ai.teemoon.inference.WireMessage
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderCapability
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the developer card shows for the last request. Seeded when the request goes out, refined as results land. */
data class LastRequestDebugInfo(
    val providerName: String,
    val modelID: String = "",
    val url: String?,
    val requestHeaders: Map<String, String>?,
    val requestBodyJson: String?,
    val sealedBodyJson: String? = null,
    val responseBody: String?,
    val toolCalls: List<ToolCallRecord>,
    val threadID: String,
    val totalDuration: Double?,
    val timeToFirstToken: Double?,
    val thinkingTime: Double? = null,
    val outputTokens: Int?,
    val promptBudget: PromptBudget? = null,
    val isE2EEActive: Boolean,
    val teeVerification: ResponseVerification?,
    /** On-device turns only: the engine's own account (backend, drafter, load, prefill). See [localStatsLine]. */
    val localStats: ai.teemoon.inference.LocalTurnStats? = null,
    /** Where the send's time went, offsets from the send: gate, headers, first token, first answer, each tool, done. See [TurnPhase.line]. */
    val phasesLine: String? = null,
    /** The card's cache figure (TurnPhase.cacheLine); the phases line itself stays in the copied text only (iOS). */
    val cacheLine: String? = null,
) {
    val generationTime: Double?
        get() { val total = totalDuration ?: return null; val ttft = timeToFirstToken ?: return null; return maxOf(0.0, total - ttft) }
    /**
     * Tokens over the window the model was actually producing: thinking plus generation, never the network wait. Unknown (null,
     * so the card leaves it out) under [MIN_SPEED_WINDOW_S]: a reply read in one gulp has a window of a few milliseconds, and
     * "gen 0.0s · 11tok · 4114tok/s" was a speed nobody got (the maintainer's iPhone, 2026-11-30, a title request).
     */
    val tokensPerSecond: Double?
        get() { val tokens = outputTokens ?: return null; val window = (thinkingTime ?: 0.0) + (generationTime ?: 0.0); return if (window >= MIN_SPEED_WINDOW_S) tokens / window else null }

    /**
     * On-device turns only, the card's FIRST line: the speeds, decode first (what the reader feels — how fast the answer
     * streams), then prefill, then where they came from — "decode 96tok/s · prefill 2139tok/s · gpu + speculative". The
     * timing chain moves under it and drops its tok/s, so decode appears once. No load time: the engine loads when
     * Gemma is chosen in the where chip (the warm-up), not when a message is sent, so it is not this turn's. Cloud turns
     * have no speed line: there, prefill cannot be told apart from the network.
     */
    val localStatsLine: String?
        get() = localStats?.let { s ->
            listOfNotNull(tokensPerSecond?.let { String.format(java.util.Locale.US, "decode %.0ftok/s", it) },
                String.format(java.util.Locale.US, "prefill %.0ftok/s", s.prefillTokensPerSecond),
                s.backend + if (s.speculative) " + speculative" else "").joinToString(" · ")
        }

    /** The first line's tok/s, unless the second line carries it (on-device). */
    val firstLineTokensPerSecond: Double? get() = if (localStats != null) null else tokensPerSecond

    /** The timing chain, card and copied text alike: `6.9s · ttft 1.4s · gen 5.5s · 412tok · 75tok/s`. */
    val timingLine: String?
        get() = listOfNotNull(totalDuration?.let { secs(it) }, timeToFirstToken?.let { "ttft ${secs(it)}" }, thinkingTime?.let { "think ${secs(it)}" },
            generationTime?.let { "gen ${secs(it)}" }, outputTokens?.let { "${it}tok" }, firstLineTokensPerSecond?.let { String.format(Locale.US, "%.0ftok/s", it) })
            .takeIf { it.isNotEmpty() }?.joinToString(" · ")

    /** The turn's reasoning level, "effort high" or "thinking on": the body that went out, or on device its header (iOS). */
    val effortLevel: String? get() = ai.teemoon.inference.ReasoningEffort.sentLevel(requestBodyJson) ?: requestHeaders?.get("thinking")?.let { "thinking $it" }

    /** The card's row (the maintainer): the timing chain, then `effort low · cache 92%`. The copied text keeps its own lines. */
    val cardTimingLine: String?
        get() = listOfNotNull(timingLine, effortLevel, cacheLine).takeIf { it.isNotEmpty() }?.joinToString(" · ")

    private fun secs(d: Double) = String.format(Locale.US, "%.1fs", d)

    companion object {
        /** The shortest generation window a speed is worked out over: below it the card prints "gen 0.0s" and no tok/s. */
        const val MIN_SPEED_WINDOW_S = 0.1

        /** The title request's row in the turn's card: "title request · 0.5s · 11tok" (its total time and its tokens; unknowns left out). */
        fun titleRowLabel(title: LastRequestDebugInfo): String =
            listOfNotNull("title request", title.totalDuration?.let { String.format(Locale.US, "%.1fs", it) }, title.outputTokens?.let { "${it}tok" }).joinToString(" · ")
    }
}

class ChatGeneration {
    @Volatile var running = false
    /**
     * Which turn is current: bumped by every [beginTurn]. A callback that outlives its turn's coroutine — an on-device
     * tool runs inside LiteRT's loop, not the turn's job — compares the turn it was made for (pm sweep 2026-11-06, G1).
     */
    @Volatile var turn = 0L
    @Volatile var cancelled = false
    var output = ""
    var lastError: LlmError? = null
    var lastErrorThreadID: String? = null
    @Volatile var lastRequestDebugInfo: LastRequestDebugInfo? = null
    val groundingSources = ArrayList<GroundingSource>()
    val searchQueries = ArrayList<String>()
    @Volatile var isExecutingTools = false
    /** The turn currently waiting on the model, or null. Monotonic: a late "awaiting" for an older turn cannot resurrect the spinner. */
    @Volatile var awaitingTurn: Int? = null
    val isAwaitingModel: Boolean get() = awaitingTurn != null
    /**
     * Think Harder's old reply while the new one has no text (ReplySupersession). Set and cleared by ChatViewModel,
     * which also leaves it out of the request and notes the swap — the loop is GenerationEngine's, not this class's.
     */
    @Volatile var superseding = ReplySupersession()

    /** The query the model asked for while keyless, until it attaches to the reply's message. */
    var unconfiguredSearchQuery: String? = null
    var unconfiguredSearchThreadID: String? = null
    /** Offer cards outlive the turn that raised them: the answer stands; the card explains it. */
    val offerByMessageID = LinkedHashMap<String, String>()
    /**
     * The place each offer card was raised at (audit L2): its question, the thread, and the place, model and address the
     * turn went to. The card's key re-asks THERE or nowhere, as the Settings route does (audit F1).
     */
    val offerPinByMessageID = LinkedHashMap<String, PendingSearchRetry>()
    val declinedOfferThreadIDs = HashSet<String>()
    /**
     * Whether the phone has a network (iOS fix/121-offline-brave-card 0df3d8d). The app reads NetworkPathObserver
     * (ChatViewModel's isOnline); tests replace it. Read at attach and again when the keyless offer would raise its card.
     */
    @Volatile var isNetworkSatisfied: () -> Boolean = { true }

    /**
     * The question a search offer was raised for, and the place it was asked of: [placeID] and [model] are the turn's own
     * provider, read once at its send. A re-ask goes to that place and model or nowhere (1.2.1 audit F1): the retry
     * recorded only the thread and the question, and a question asked on the device was re-asked of a cloud setup added
     * in the same settings visit — the question, its photos and the chat history, with no tap. No defaults: a pending
     * retry without its place cannot be made.
     *
     * [endpoint] is the address that turn was sent to, as SearchKeyRetry.endpointOf reads it (the provider store's endpointKey:
     * the whole address, path included).
     * The edit form changes a place's address and keeps its id and model (pm 2026-12-16): without it, the id and the
     * model still matched and the re-ask went to the new address.
     */
    data class PendingSearchRetry(val threadID: String, val userMessageID: String, val placeID: String, val model: String, val endpoint: String)
    /** Set when the user taps set-it-up; consumed (even keyless) the moment the key screen closes. A generation reset does not clear it. */
    var pendingSearchRetry: PendingSearchRetry? = null

    var startTimeMs: Long? = null
    var firstTokenTimeMs: Long? = null
    /** When the attestation gate let the send go (seedDebugInfo runs right after prepareTurn): the card's "gate". */
    var gateAtMs: Long? = null
    /** This turn is the chat's first message: nothing of it can be in a provider's cache yet (the card says so). */
    var turnIsFirstMessage = false
    fun elapsedSeconds(nowMs: Long): Double? = startTimeMs?.let { (nowMs - it) / 1000.0 }

    fun stop() { cancelled = true }

    /** generate()'s prologue: everything per-turn is cleared. The offer map, the declined threads and the pending retry are NOT — they outlive a turn. */
    @Synchronized fun beginTurn(nowMs: Long): Boolean {
        if (running) return false
        running = true; cancelled = false; output = ""; turn += 1
        groundingSources.clear(); searchQueries.clear(); isExecutingTools = false; awaitingTurn = null
        unconfiguredSearchQuery = null; unconfiguredSearchThreadID = null
        lastError = null; lastErrorThreadID = null; lastRequestDebugInfo = null
        startTimeMs = nowMs; firstTokenTimeMs = null; gateAtMs = null; lastPhases = emptyList()
        return true
    }

    @Synchronized fun endTurn() { running = false; awaitingTurn = null }

    /** True the first time a turn produces output — the "recently used" moment. */
    @Synchronized fun markFirstToken(nowMs: Long): Boolean {
        if (firstTokenTimeMs != null) return false
        firstTokenTimeMs = nowMs; return true
    }

    @Synchronized fun noteAwaiting(turn: Int, awaiting: Boolean) {
        if (awaiting) { if ((awaitingTurn ?: Int.MIN_VALUE) < turn) awaitingTurn = turn }
        else if (awaitingTurn == turn) awaitingTurn = null
    }
    @Synchronized fun noteSources(sources: List<GroundingSource>) { groundingSources.addAll(sources) }
    @Synchronized fun noteQueries(queries: List<String>) { searchQueries.addAll(queries); isExecutingTools = true }
    @Synchronized fun noteToolExecutionEnded() { isExecutingTools = false }

    // MARK: - Search offer (ChatGeneration+SearchOffer)

    @Synchronized fun attachPendingOffer(messageID: String) {
        val query = unconfiguredSearchQuery ?: return
        offerByMessageID[messageID] = query
        unconfiguredSearchQuery = null; unconfiguredSearchThreadID = null
    }

    @Synchronized fun declineOffer(threadID: String, messageIDs: Collection<String>) {
        declinedOfferThreadIDs.add(threadID)
        for (id in messageIDs) { offerByMessageID.remove(id); offerPinByMessageID.remove(id) }
        unconfiguredSearchQuery = null; unconfiguredSearchThreadID = null
    }

    /**
     * Keyless still attaches the tool, so the model can SAY it wanted the web —
     * that is the only honest trigger for the offer card. A thread whose offer
     * was declined stops paying for the schema while keyless; once a key
     * exists it attaches again. Built-in grounding never attaches it.
     *
     * ON DEVICE the model pays for the schema in prefill, so (the maintainer, 2026-10-28; iOS): a key with the web chip
     * off sends nothing, and keyless sends [WebSearchOfferTool], the offer trigger with `query` only. Cloud is unchanged.
     */
    fun makeGroundingTools(provider: Provider, groundingAPIKey: String?, threadID: String, localContextTokens: Int? = null, today: String? = null,
                           searchTurnedOff: Boolean = false,
                           /**
                            * #65 4a rule 1 strict (the maintainer's call, 2026-12-18): a released held question runs with NO tools. It was
                            * asked of the phone while it downloaded and goes by itself; a web search would carry it to Brave. So does
                            * any phone turn whose history holds a phone-only question not yet answered (HeldSendMachine.phoneOnly).
                            */
                           heldRelease: Boolean = false): List<Tool> {
        if (heldRelease) return emptyList()
        val offerDeclined = synchronized(this) { threadID in declinedOfferThreadIDs }
        val keyless = groundingAPIKey.isNullOrEmpty()
        if (ProviderCapability.BUILT_IN_GROUNDING in provider.capabilities || !provider.modelSupportsTools
            // keyless + offline (backlog #15, iOS fix/121-offline-brave-card 0df3d8d): the offer tool could only raise a
            // setup card for a key the phone cannot use; offline Gemma drew it under its answer. With a key, nothing changes.
            || (keyless && (offerDeclined || !isNetworkSatisfied()))
            || (provider.isLocal && searchTurnedOff)) return emptyList()
        val madeFor = turn
        val onUnconfiguredSearch: (String) -> Unit = { query ->
            synchronized(this) {
                // a stopped turn's search, still running on the device, raises no offer in the next turn;
                // nor does a search after the network dropped mid-turn (the attach-time check above saw it online)
                if (turn == madeFor && unconfiguredSearchQuery == null && isNetworkSatisfied()) { unconfiguredSearchQuery = query; unconfiguredSearchThreadID = threadID }
            }
        }
        if (provider.isLocal && keyless) return listOf(WebSearchOfferTool(onUnconfiguredSearch))
        // android-only: the payload is sized to the local bundle's window (an NPU bundle's is 4096, compiled in); docs/ANDROID_NATIVE.md.
        val tool = BraveWebSearchTool(apiKey = groundingAPIKey ?: "", onDevice = provider.isLocal,
            contextTokens = localContextTokens ?: GroundingBudget.measuredContextTokens, today = today)
        tool.onUnconfiguredSearch = onUnconfiguredSearch
        return listOf(tool)
    }

    // MARK: - Debug info (ChatGeneration+Stream)

    @Synchronized fun seedDebugInfo(providerName: String, modelID: String, url: String?, threadID: String, expectingE2EE: Boolean, nowMs: Long = System.currentTimeMillis()) {
        gateAtMs = nowMs
        lastRequestDebugInfo = LastRequestDebugInfo(providerName = providerName, modelID = modelID, url = url, requestHeaders = null, requestBodyJson = null,
            responseBody = null, toolCalls = emptyList(), threadID = threadID, totalDuration = null, timeToFirstToken = null, outputTokens = null,
            isE2EEActive = expectingE2EE, teeVerification = null)
    }

    /** onSuccess: fold what the transport reported over what the seed already knows. */
    @Synchronized fun recordSuccess(result: RequestResult, providerName: String, modelID: String, threadID: String) {
        val existing = lastRequestDebugInfo
        val preservedResponse = result.responseBody ?: existing?.responseBody
        val thought: Double? = run {
            val first = result.firstTokenAt ?: return@run null
            val visible = result.firstVisibleTokenAt ?: return@run null
            val gap = Duration.between(first, visible).toNanos() / 1e9
            if (gap > 0.05) gap else null     // below that it is jitter
        }
        lastRequestDebugInfo = LastRequestDebugInfo(
            providerName = providerName, modelID = modelID, url = result.url, requestHeaders = result.requestHeaders,
            requestBodyJson = result.requestBodyJson, sealedBodyJson = result.sealedBodyJson, responseBody = preservedResponse,
            toolCalls = result.toolCalls, threadID = threadID, totalDuration = existing?.totalDuration, timeToFirstToken = existing?.timeToFirstToken,
            thinkingTime = thought ?: existing?.thinkingTime, outputTokens = result.outputTokens ?: existing?.outputTokens,
            promptBudget = result.promptBudget ?: existing?.promptBudget,
            isE2EEActive = result.isE2eeActive, teeVerification = result.teeVerification ?: existing?.teeVerification,
            localStats = result.localStats ?: existing?.localStats,
            phasesLine = phasesLine(result.phases) ?: existing?.phasesLine,
            cacheLine = TurnPhase.cacheLine(result.phases, turnIsFirstMessage, TurnPhase.cacheReporting(
                host = result.url?.let { runCatching { java.net.URI(it).host }.getOrNull() }, onDevice = result.localStats != null,
                isE2EE = result.isE2eeActive)) ?: existing?.cacheLine)
        if (result.phases.isNotEmpty()) lastPhases = result.phases
    }

    /** The phases the card's line was built from, so a late verdict can add its mark. */
    private var lastPhases: List<TurnPhase> = emptyList()

    /**
     * The reply-signature verdict, after the turn closed (iOS). Only the card of the same send takes it — the
     * same thread, and the same turn ([turnStartMs]); a verdict for an older send must not relabel a newer card.
     */
    @Synchronized fun applyLateVerification(verification: ResponseVerification, threadID: String, turnStartMs: Long?, nowMs: Long = System.currentTimeMillis()) {
        val info = lastRequestDebugInfo ?: return
        if (info.threadID != threadID || startTimeMs != turnStartMs) return
        lastPhases = lastPhases + TurnPhase(TurnPhase.Kind.VERIFIED, Instant.ofEpochMilli(nowMs))
        lastRequestDebugInfo = info.copy(teeVerification = verification, phasesLine = phasesLine(lastPhases) ?: info.phasesLine)
    }

    private fun phasesLine(phases: List<TurnPhase>): String? {
        val start = startTimeMs ?: return null
        if (phases.isEmpty()) return null
        val gate = gateAtMs?.let { TurnPhase(TurnPhase.Kind.GATE, Instant.ofEpochMilli(it)) }
        return TurnPhase.line(Instant.ofEpochMilli(start), listOfNotNull(gate) + phases)
    }

    /**
     * generate()'s epilogue. Totals land on the debug card, and a turn that ended
     * with nothing to show — no error, not cancelled, blank output — becomes an
     * error the user can act on, worded by whether searches ran.
     */
    @Synchronized fun finishGeneration(providerName: String, baseURL: String?, threadID: String, toolCalls: List<ToolCallRecord>, landed: RequestResult?, nowMs: Long): LlmError? {
        val existing = lastRequestDebugInfo
        if (lastError == null && existing != null) {
            val total = elapsedSeconds(nowMs)
            val ttft = firstTokenTimeMs?.let { ft -> startTimeMs?.let { (ft - it) / 1000.0 } }
            lastRequestDebugInfo = existing.copy(
                responseBody = output.ifEmpty { null },
                toolCalls = if (toolCalls.isEmpty()) existing.toolCalls else toolCalls,
                totalDuration = total, timeToFirstToken = ttft,
                outputTokens = existing.outputTokens ?: (if (output.isEmpty()) null else output.length / 4),
                isE2EEActive = landed?.isE2eeActive ?: existing.isE2EEActive,
                teeVerification = landed?.teeVerification ?: existing.teeVerification)
        }
        if (lastError == null && !cancelled && output.trim().isEmpty()) {
            val searches = toolCalls.size
            lastError = LlmError(LlmError.Source.Provider(providerName),
                if (searches > 0) "$providerName ran $searches search${if (searches == 1) "" else "es"} but didn't write an answer. ask again to retry."
                else "$providerName sent an empty answer. ask again to retry.",
                url = baseURL)
            lastErrorThreadID = threadID
        }
        return lastError
    }

    companion object {
        /** The transcript as the wire sees it: system prompt (unless the provider forbids one), then the prior turns, capped from the END so the newest survive. */
        /**
         * The ONE rule for a history row that goes on the wire (security check of the armed-latch round, I4): what [buildWireMessages]
         * keeps, and what ChatViewModel counts as sent ("carried") before the same cap — any role the wire drops is left
         * out of both, so the count can never disagree with the bytes.
         */
        fun goesOnWire(role: String): Boolean = role == "user" || role == "assistant"

        fun buildWireMessages(messages: List<WireMessage>, systemPrompt: String, maxMessages: Int?, omitSystemPrompt: Boolean = false): List<WireMessage> {
            val wire = ArrayList<WireMessage>()
            if (!omitSystemPrompt) wire += WireMessage("system", systemPrompt)
            val prior = messages.dropLast(1).filter { goesOnWire(it.role) }
            val priorToInclude = if (maxMessages != null) prior.takeLast(maxOf(0, maxMessages - 1)) else prior
            for (message in priorToInclude) when (message.role) {
                "user", "assistant" -> wire += message   // images ride along (IMAGES.md §4); ImageHistory caps them
            }
            return wire
        }

        /**
         * `{{date}}` (and the older `{{datetime}}`, same meaning) resolves to the DAY, never the minute: the system prompt
         * opens every request, and a prefix that changes each minute misses every provider's prompt cache (pm,
         * 2026-10-19: Fireworks cached 0 → 3718 of 3847 tokens on a repeat, and 0 again when only the minute changed).
         * The minute rides on each user turn instead ([timeNote]). On device it is also what lets a kept Conversation
         * serve the next turn (ConversationReuse). What the day says is the destination's (DisclosurePolicy.dateLine,
         * iOS): local with the zone named once, or the UTC day — in English either way.
         */
        fun resolvePromptTemplates(prompt: String, now: ZonedDateTime = ZonedDateTime.now(),
                                   disclosure: ai.teemoon.providers.DisclosurePolicy = ai.teemoon.providers.DisclosurePolicy(ai.teemoon.providers.DisclosurePolicy.Tier.PRIVATE, now.zone)): String {
            val day = disclosure.dateLine(now.toInstant())
            return prompt.replace("{{datetime}}", day).replace("{{date}}", day)
        }

        /** Whether the persona asked for the date, and so each user turn gets its time. */
        fun wantsTimeNotes(systemPrompt: String, omitSystemPrompt: Boolean): Boolean =
            !omitSystemPrompt && ("{{date}}" in systemPrompt || "{{datetime}}" in systemPrompt)

        /**
         * Appended to a user turn on the wire, never stored: the message's OWN timestamp is the source, so the same turn
         * renders the same bytes on every request (a cached prefix and a kept on-device conversation both depend on it).
         * As the CURRENT request's [disclosure] renders it, earlier turns too (DisclosurePolicy.sentAt).
         */
        fun timeNote(sentAtMs: Long, disclosure: ai.teemoon.providers.DisclosurePolicy = ai.teemoon.providers.DisclosurePolicy(ai.teemoon.providers.DisclosurePolicy.Tier.PRIVATE)): String =
            disclosure.sentAt(java.time.Instant.ofEpochMilli(sentAtMs))
    }
}
