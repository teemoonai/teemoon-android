package ai.teemoon.inference

import ai.teemoon.confidential.NearWire
import ai.teemoon.confidential.SignatureHolds
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.permitForTests
import ai.teemoon.providers.Provider
import okhttp3.OkHttpClient

fun OpenAiTransport(
    endpoint: String, model: String, apiKey: String? = null, authHeaderName: String? = null, client: OkHttpClient? = null, teeContext: TeeContext? = null,
    nearWire: NearWire? = null, extraParams: Map<String, String> = emptyMap(), providerName: String = endpoint, sleepMs: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    effort: ReasoningEffort.For? = null, affinityID: String? = null, streamIdleMs: Long = StreamTimeouts.STREAM_IDLE_MS,
    newProgress: () -> StreamTimeouts.Progress = { StreamTimeouts.Progress() }, maxTokens: Int? = null, lowestEffort: Boolean = false,
    onReasoningStarted: () -> Unit = {}, onReplyFinished: () -> Unit = {}, setupStands: () -> Boolean = { true }, signatureHolds: SignatureHolds = SignatureHolds.shared,
): OpenAiTransport = OpenAiTransport(
    permitForTests(Provider(id = "test", name = providerName, endpoint = endpoint, model = model, authHeaderName = authHeaderName, extraParams = extraParams), apiKey, teeContext),
    client, nearWire, sleepMs, effort, affinityID, streamIdleMs, newProgress, maxTokens, lowestEffort, onReasoningStarted, onReplyFinished, setupStands, signatureHolds)
