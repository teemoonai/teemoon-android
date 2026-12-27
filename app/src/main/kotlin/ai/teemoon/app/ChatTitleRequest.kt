// ports: teemoon/Chat/ChatTitleRequest.swift (iOS v1.3.0; lostOnTheWay; first ported)
//
// The one title request a new chat makes after its first reply (docs/CHAT_TITLES.md "Where it goes", "The request").
package ai.teemoon.app

import ai.teemoon.chat.ChatTitlePrompt
import ai.teemoon.confidential.TeeContext
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.OpenAiTransport
import ai.teemoon.inference.ReasoningEffort
import ai.teemoon.providers.Provider
import okhttp3.OkHttpClient

/**
 * The turn's provider, model and key on their own transport call. Never `ChatGeneration`'s send path (it owns the chat's
 * error and last-request card), and never `ConfidentialSession.finishTurn` / `abandonTurn` / `prepareTurn` (a title is not a
 * message: it opens no turn and books no outcome).
 */
object ChatTitleRequest {
    /**
     * The transport the title takes; null sends nothing. [ChatViewModel] gets one from the host (AppState.titleTransportFor) and a
     * test injects a fake.
     */
    typealias MakeTransport = (place: Provider, context: TeeContext?) -> GenerationTransport?

    /**
     * [reply] is the reply's content, never its reasoning; null when the request failed or the reply was not read whole.
     * [dropped]: lost on the way, not refused ([lostOnTheWay]), so one retry may (iOS). An HTTP error, a TLS or pin
     * failure, an empty answer or a refusal is final.
     */
    class Outcome(val reply: String?, val debugInfo: LastRequestDebugInfo, val dropped: Boolean = false)

    fun messages(firstUserText: String, firstReply: String): List<Map<String, Any>> = listOf(
        mapOf("role" to "system", "content" to ChatTitlePrompt.system),
        mapOf("role" to "user", "content" to ChatTitlePrompt.user(firstUserText, firstReply)))

    /**
     * The turn's own path over HTTP, sealed when [teeContext] carries a peer: the place's own endpoint, model, key, auth header and
     * extra parameters, the gateway pin that [teeContext] brings, and nothing else; [ChatTitlePrompt.maxTokens], the lowest level, no tools.
     * Null for an on-device place: 1.2.0 titles no on-device chat (ChatViewModel.requestTitleIfDue). [client] and [nearWire] are a test's
     * stand-ins for the network.
     */
    fun liveTransport(place: Provider, apiKey: String, teeContext: TeeContext?, client: OkHttpClient? = null,
                      nearWire: ai.teemoon.confidential.NearWire? = null): GenerationTransport? {
        if (place.isLocal) return null
        return OpenAiTransport(place.chatCompletionsUrl, place.model, apiKey = apiKey, authHeaderName = place.authHeaderName, client = client,
            teeContext = teeContext, nearWire = nearWire, extraParams = place.extraParams, providerName = place.name,
            effort = ReasoningEffort.For(ReasoningEffort.FAST, place), maxTokens = ChatTitlePrompt.maxTokens, lowestEffort = true,
            // The Messages wire (backlog #23, §6.6): the same builder, no tools, the title's own max_tokens. Thinking cannot be turned
            // off on Opus/Sonnet 5.5, so it counts against the cap; a reply that ends on thinking alone gives no title (§11 Q7): titled as any other.
            anthropicThinking = ai.teemoon.inference.AnthropicMessagesRequest.thinking(place))
    }

    /**
     * iOS `lostOnTheWay`: the connection lost, timed out, offline, or cancelled — raw or inside an [ai.teemoon.inference.LlmError].
     * iOS's URLError codes, on OkHttp: a reset or abort ([java.net.SocketException], ConnectException with it), a stream cut short
     * ([java.io.EOFException]), a time-out ([java.io.InterruptedIOException], SocketTimeoutException with it), no DNS
     * ([java.net.UnknownHostException]), OkHttp's "Canceled". A coroutine cancellation (iOS's CancellationError) is caught by the
     * caller, which sees the job end. Not a TLS or pin failure: that is a verdict, not a drop.
     */
    fun lostOnTheWay(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(8).any {
        it is java.net.SocketException || it is java.io.EOFException || it is java.io.InterruptedIOException ||
            it is java.net.UnknownHostException || (it is java.io.IOException && it.message == "Canceled")
    }

    /** Sends the request once. Never throws (but for a cancellation): a failure is an outcome with no reply, and its card says what went out. */
    suspend fun run(transport: GenerationTransport, place: Provider, threadId: String, sealed: Boolean, firstUserText: String, firstReply: String,
                    nowMs: () -> Long = { System.currentTimeMillis() }): Outcome {
        val started = nowMs()
        val messages = messages(firstUserText, firstReply)
        return try {
            val out = transport.runTurn(messages, includeTools = false, tools = emptyList(), onPartial = {})
            val r = out.report
            val info = LastRequestDebugInfo(
                providerName = place.name, modelID = place.model, url = r.url, requestHeaders = r.requestHeaders,
                requestBodyJson = r.requestBodyJson, sealedBodyJson = r.sealedBodyJson, responseBody = out.content, toolCalls = emptyList(),
                threadID = threadId, totalDuration = (nowMs() - started) / 1000.0,
                timeToFirstToken = r.firstVisibleTokenAt?.let { first -> (first.toEpochMilli() - (r.responseAt?.toEpochMilli() ?: started)) / 1000.0 },
                outputTokens = out.completionTokens, isE2EEActive = r.isE2eeActive, teeVerification = null, localStats = r.localStats)
            // read whole: a stream that closed with no end marker or no finish reason, or a content filter, is not a title
            val whole = !(out.endedWithoutDone && out.finishReason == null) && out.finishReason != "content_filter"
            // a provider that writes its sources and cost into the text does so here too: the card keeps what came, the title never sees it
            val said = if (ai.teemoon.providers.ProviderCapability.BUILT_IN_GROUNDING in place.capabilities) ai.teemoon.inference.BraveAnswersFormat.split(out.content, ended = true).visible else out.content
            Outcome(if (whole) said else null, info)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            val llm = e as? ai.teemoon.inference.LlmError
            Outcome(null, LastRequestDebugInfo(
                providerName = place.name, modelID = place.model, url = llm?.url, requestHeaders = llm?.requestHeaders, requestBodyJson = llm?.requestBodyJson,
                responseBody = llm?.responseBody ?: llm?.userMessage ?: e.toString(), toolCalls = emptyList(), threadID = threadId,
                totalDuration = (nowMs() - started) / 1000.0, timeToFirstToken = null, outputTokens = null, isE2EEActive = sealed, teeVerification = null),
                dropped = lostOnTheWay(e))
        }
    }
}
