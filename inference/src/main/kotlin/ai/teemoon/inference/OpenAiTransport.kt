// ports: teemoon/Inference/HTTPTransport.swift (iOS v1.2.1) — REBUILD (§5.3) over OkHttp
//        + 6c364e33: a sealed request arms its near.ai model as it goes to the network (TeeContext.noteSealedRequest)
//        + the reasoning-effort fields of 3d561c4 (sha not bumped: c238886 and c76f3bd sit between and are not audited here)
//        + the 600 s header wait / 240 s stream idle of 8780c32 (StreamTimeouts)
//        + onResponse at the response headers, for the provider wait of 9e090f8
//        + ad960c7: a model that 400s on the effort field is asked once more without it; a key the person set in
//          the provider's extra parameters wins over the effort fields
//        + d623299c: return_prompt_token_ids and return_meta_info join the plaintext-reply keys a sealed request refuses
//          (sha not bumped: the HTTPTransport.swift commits between are not audited here)
//        + 4375a385 + 6e99966d (1.1.1 audit B14): a sealed body's keys are an allow-list, numeric sampling keys only as numbers
//        + e337b78a (iOS feat/e2ee-v3, spec iOS design notes (not published), E2EE v3): a sealed turn's reply is opened whole and strictly by E2EEReplyOpener
//          before the parser sees it, nothing after [DONE] is opened (inference-sdk #169), and no answer sends the request again under
//          v2 or plaintext (sha not bumped: the HTTPTransport.swift commits between are not audited here)
//        + dad52376 (iOS release/1.1.1 only, never shipped; brought to 1.2.0 from Android 549e6415, C1b): the chat request rides
//          the client pinned to the gateway's attested key (gatewayPin / sendClient); a refusal is the "nothing was sent" LlmError;
//          1.2.0 (iOS's 1.2.0 spec): /signature/{id} rides the same pin, and a test's base client is pinned too
//        + 35ee06f2 (iOS release/1.1.2, merge b4ada7f6; red 9f488328; TLA+ E2EEVersion a2653bdb; E2EE v4 slice 2): a sealed near.ai send
//          goes out as v4 (E2EEV4.sealChat) and its reply opens only through the v4 openers; the request names the attested model id
//          (iOS design notes (not published), E2EE v3, "v4 on the send path")
//        + 02b74841 (iOS release/1.1.2, merge d26d1b8a; the maintainer 2026-12-08, via pm and release: "Remove the fallback (Recommended)"):
//          no v4-to-v3 fallback. HTTP 400 `unsupported_encryption_version` is unauthenticated, so it fails the turn like any other 400:
//          nothing is re-sent, nothing v3 leaves, the next send is v4 (sendgate.json 0.9.4 encryptionVersion)
//        + 06156a14 (1.2.0 chat titles): optional maxTokens and lowestEffort, null/false for every turn (turn bodies unchanged)
//        + android-only (backlog #51, no Swift source): one text write per network read, not per delta (SealedStreamCadenceTest;
//          docs/ANDROID_NATIVE.md, "A stream draws once per network read")
//
// The remote transport: one OpenAI-compatible chat/completions round-trip.
//
// Per turn, in order:
//   1. wire-format request construction (messages, tools, extraParams)
//   2. auth (Bearer or provider-specific header)
//   3. optional field-level E2EE sealing (E2EEPeer/E2EEStreamCodec)
//   4. one plain request; SSE parsing via SseStreamParser (a sealed reply is
//      opened line by line first, E2EEReplyOpener — a field that does not open
//      FAILS the stream, it is never rendered as message content), or direct
//      JSON handling when the server responds non-streaming
//   5. a `verify` closure that will check the TEE response signature
//
// Everything past that — executing tool calls, chaining rounds, coercing
// arguments — is GenerationEngine.
package ai.teemoon.inference

import ai.teemoon.providers.CredentialHeaders
import ai.teemoon.providers.TeemoonHttp

import ai.teemoon.confidential.E2EEError
import ai.teemoon.confidential.E2EEReplyOpener
import ai.teemoon.confidential.E2EEPeer
import ai.teemoon.confidential.E2EEStreamCodec
import ai.teemoon.confidential.E2EEV4
import ai.teemoon.confidential.E2EEV4Error
import ai.teemoon.confidential.E2EEV4SealedRequest
import ai.teemoon.confidential.E2EEV4Session
import ai.teemoon.confidential.E2EEV4StreamOpener
import ai.teemoon.confidential.E2EEVersionMemory
import ai.teemoon.confidential.ResponseVerification
import ai.teemoon.confidential.SignedExchange
import ai.teemoon.confidential.TEESignatureVerifier
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.GatewayPinRefused
import ai.teemoon.confidential.gatewayPinSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

/**
 * One OpenAI-compatible turn.
 *
 * No okhttp-sse, permanently: the response-signature check binds over the RAW
 * SSE lines rejoined with "\n", blank separators included. A library that
 * swallows framing makes that unverifiable, so the framing stays ours.
 *
 * TIMEOUTS ARE AN IDLE BOUND, NOT A TOTAL ONE. iOS is one line —
 * `URLRequest(url: endpoint, timeoutInterval: 240)` (HTTPTransport.swift:74) —
 * and URLSession's timeoutInterval measures the gap BETWEEN packets: a model
 * thinking for two minutes is slow, not dead, but a stream that keeps producing
 * never expires. OkHttp splits that in two, and this had them the wrong way
 * round: `readTimeout(0)` + `callTimeout(240)` bounds the WHOLE call, so a long
 * answer still streaming at four minutes died here and finished on iOS, while a
 * server that accepted and then went silent hung here forever and errored on iOS
 * (2026-09 port review, B5). readTimeout carries the idle bound; callTimeout is off.
 *
 * TWO IDLE BOUNDS SINCE iOS. The client's readTimeout is the wait for HEADERS, 600 s: NVIDIA's free
 * endpoint holds a queued model's request 253–282 s before the first byte, and the old 240 failed requests that were
 * only queued. Once headers are in, the body source is narrowed to [streamIdleMs] (240 s) — a stream that stops is
 * still dead after four minutes (StreamTimeouts).
 */
class OpenAiTransport(
    private val endpoint: String,
    private val model: String,
    private val apiKey: String? = null,
    /** null → "Authorization: Bearer <key>"; set → the key is sent as-is under this header (e.g. "X-Subscription-Token"). */
    private val authHeaderName: String? = null,
    client: OkHttpClient? = null,
    /** The attested context, when this turn promised sealing. null for every non-attested provider. */
    private val teeContext: TeeContext? = null,
    /** The chat connection's pin to the gateway's attested key (C1b); null when the turn has none. */
    val gatewayPin: ai.teemoon.confidential.GatewayPin.Session? = teeContext?.gatewayPinSession(),
    /** Provider extras, auto-coerced: "true"/"false" → Boolean, numbers → Double, else String. */
    private val extraParams: Map<String, String> = emptyMap(),
    /** For error attribution. */
    private val providerName: String = endpoint,
    /** Sleep seam for the signature verifier's waits. */
    private val sleepMs: suspend (Long) -> Unit = { delay(it) },
    /** null sends the provider's default. See [ReasoningEffort]. */
    private val effort: ReasoningEffort.For? = null,
    /** Per-thread routing hint for a provider's prompt cache. See [SessionAffinity]. */
    private val affinityID: String? = null,
    /** The longest gap between bytes once headers are in (StreamTimeouts; tests shorten it). */
    private val streamIdleMs: Long = StreamTimeouts.STREAM_IDLE_MS,
    /** Which E2EE version a sealed send uses: v4 (v3 only behind the `v3Only()` test seam) (iOS e2eeVersions). */
    private val e2eeVersions: E2EEVersionMemory = E2EEVersionMemory.shared,
    /**
     * Set only by the title request (ChatTitleRequest; iOS HTTPTransport.maxTokens): a turn sends none, and adding a
     * key moves every turn's bytes and its prompt cache. Wins over a place's extra parameter and over Think Harder's cap.
     */
    private val maxTokens: Int? = null,
    /** The title request's lowest level: ignores developer mode's pick ([ReasoningLevel.chosen]) (iOS lowestEffort). */
    private val lowestEffort: Boolean = false,
) : GenerationTransport {
    // the header this key goes out under, registered before any turn, so a card copied before the first request masks it
    init { if (!apiKey.isNullOrBlank()) authHeaderName?.let(CredentialHeaders::register) }


    private val json = Json { ignoreUnknownKeys = true }
    // `client` is the base (the chat client, or a test's stand-in for the network). A turn with a pin sends EVERY request of its
    // near.ai TEE context on the client pinned to the gateway's attested key (1.2.0): the chat request and /signature/{id}, which
    // carries the API key. Never the plain client, a test's base included: the pin is layered over whatever base is given.
    // Not pinned, as written residuals (STATE.md; iOS's 1.2.0 spec): the model and GPU attestation legs and the enclave list
    // (AttestationService; they prove themselves by their quotes and are fetched before any pin exists), and KeySaveCheck's
    // gateway GET (providers; a key check, no TEE context yet).
    private val client: OkHttpClient = client ?: chatClient()
    internal val sendClient: OkHttpClient = gatewayPin?.clientOver(this.client) ?: this.client

    companion object {
        /**
         * Under E2EE v2 near.ai's proxy returns some reply fields in plaintext, but only when the request asks for one
         * (audit 2026-11-06, proxy 0be4ee8f; conformance/e2ee-request-keys.json). A sealed request carrying any of these
         * keys, at any depth, is refused before the wire; top_logprobs rides with logprobs. teemoon never adds them —
         * this is the guard for a place's extra parameters, which no screen sets today. iOS (audit, sglang
         * 3eccc307 serving_chat.py:2047): return_prompt_token_ids alone makes the whole conversation's prompt token ids
         * come back in plaintext at v2; return_meta_info joins it. `stop` stays allowed — it echoes only the user's own
         * stop string. conformance/e2ee-request-keys.json holds the same list; keep them equal.
         */
        val PLAINTEXT_REPLY_KEYS = setOf(
            "prompt_logprobs", "return_token_ids", "return_prompt_text", "return_hidden_states", "logprobs", "top_logprobs",
            "return_prompt_token_ids", "return_meta_info",
        )
        /**
         * The only top-level keys a sealed body may carry: what [makeBody] sends to near.ai (iOS, audit 1.1.1 B14:
         * the deny-list above became an allow-list). Anything else is refused before the wire, not dropped. The eight
         * plaintext-reply keys stay refused at every depth. conformance/e2ee-request-keys.json `allowedTopLevelKeys` holds
         * the same list; keep them equal. `tool_choice` is [SEALED_ENUM_KEYS]'s, not here.
         */
        val SEALED_REQUEST_KEYS: Set<String> = setOf(
            "model", "messages", "stream", "stream_options", "tools", "reasoning_effort", "max_tokens",
        )
        /** Sampling parameters a sealed body may carry, only as a JSON number (iOS, B14 option 1, the maintainer). conformance: `numericTopLevelKeys`. */
        val SEALED_NUMERIC_KEYS: Set<String> = setOf(
            "temperature", "top_p", "top_k", "min_p", "seed", "presence_penalty", "frequency_penalty", "repetition_penalty",
        )
        /** Keys a sealed body may carry with one of these strings only. conformance: `enumTopLevelKeys`. */
        val SEALED_ENUM_KEYS: Map<String, Set<String>> = mapOf("tool_choice" to setOf("auto", "none"))

        /** A parsed JSON number: not a string, bool or null, and finite (a text-bearing field never rides as a "number"). */
        private fun isJsonNumber(v: JsonElement): Boolean =
            v is JsonPrimitive && v !is JsonNull && !v.isString && v.content.toDoubleOrNull()?.isFinite() == true

        /** iOS HTTPTransport.isSealable: only allow-listed keys, numeric keys as numbers, enum keys as listed strings, no plaintext-reply key at any depth. */
        internal fun isSealable(body: JsonElement): Boolean {
            val fields = body as? JsonObject ?: return false
            if (keysAtAnyDepth(fields).intersect(PLAINTEXT_REPLY_KEYS).isNotEmpty()) return false
            return fields.all { (key, value) ->
                when {
                    key in SEALED_REQUEST_KEYS -> true
                    key in SEALED_NUMERIC_KEYS -> isJsonNumber(value)
                    else -> SEALED_ENUM_KEYS[key]?.let { allowed -> value is JsonPrimitive && value.isString && value.content in allowed } ?: false
                }
            }
        }
        /** …and a sealed request goes only to chat completions (`logprobs` leaks on /v1/completions). */
        const val SEALED_PATH_SUFFIX = "/chat/completions"

        private fun keysAtAnyDepth(e: JsonElement): Set<String> = when (e) {
            is JsonObject -> e.keys + e.values.flatMap { keysAtAnyDepth(it) }
            is JsonArray -> e.flatMap { keysAtAnyDepth(it) }.toSet()
            else -> emptySet()
        }

        /** The chat client: connect 15 s, the wait for headers (and for the upload), and no total bound. */
        fun chatClient(): OkHttpClient = TeemoonHttp.builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(StreamTimeouts.HEADER_WAIT_MS, TimeUnit.MILLISECONDS)   // the wait for headers; the stream's own bound is set on its source
            // The upload's idle bound is the header wait too, as iOS's timeoutIntervalForRequest covers both. OkHttp's default
            // is 10 s with no bytes moving, and an image turn carries the earlier images (4 × ~0.9 MB at 2048 px): on
            // the maintainer's Pixel the fourth image message failed "SocketTimeoutException: timeout" on every retry (2026-10-28),
            // the exact error a 10 s stall raises here, while the same bodies sent from the Mac passed.
            .writeTimeout(StreamTimeouts.HEADER_WAIT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)   // no total bound: a long stream must be allowed to finish
            .build()

        /**
         * The `tools` array as it goes on the wire (iOS HTTPTransport.wireTools, ca3d155). The on-device card shows the
         * same JSON (LiteRTTransport.prettyRequest).
         */
        fun wireTools(tools: List<Tool>): JsonArray = JsonArray(tools.map { t ->
            JsonObject(mapOf("type" to JsonPrimitive("function"), "function" to JsonObject(mapOf(
                "name" to JsonPrimitive(t.name), "description" to JsonPrimitive(t.description), "parameters" to GenerationEngine.flattenedToolSchema(t)))))
        })
    }

    /** The raw response text of the last turn, exactly as received, for signature binding. */
    var lastRawTranscript: String = ""
        private set
    /** The last turn's completion id — the key under which the gateway stores its signature. */
    var lastChatCompletionId: String? = null
        private set

    override suspend fun runTurn(
        messages: List<Map<String, Any>>,
        includeTools: Boolean,
        tools: List<Tool>,
        onPartial: (String) -> Unit,
    ): TurnResult = runTurn(messages, includeTools, tools, onResponse = {}, onPartial)

    override suspend fun runTurn(
        messages: List<Map<String, Any>>,
        includeTools: Boolean,
        tools: List<Tool>,
        onResponse: () -> Unit,
        onPartial: (String) -> Unit,
    ): TurnResult = withContext(Dispatchers.IO) {
        val codec = teeContext?.e2eePeer?.let { E2EEStreamCodec(it) }
        // v4; no server answer moves a send to v3 (iOS).
        val useV4 = codec != null && e2eeVersions.version == E2EEV4.VERSION
        var v4Session: E2EEV4Session? = null

        // 1. Wire-format request body (plaintext).
        val plaintextBody = makeBody(messages, includeTools, tools)

        // 2. Auth.
        val headers = LinkedHashMap<String, String>()
        headers["Content-Type"] = "application/json"
        affinityID?.let { id -> SessionAffinity.header(endpoint)?.let { headers[it] = id } }
        CredentialHeaders.attach(headers, apiKey.orEmpty(), authHeaderName)

        // 3. E2EE sealing. `codec != null` means THIS turn promised sealing
        // (attested provider with an established E2EE peer), so a sealing
        // failure must fail CLOSED: throw before anything touches the wire.
        // The plaintext path below exists ONLY for `codec == null`
        // (non-attested providers, which must keep sending normally).
        var isE2EEActive = false
        var bodyToSend = plaintextBody
        if (codec != null) {
            if (useV4) {
                // The model attestation JSON's model_name (the quote does not bind it), else the requested id: iOS HTTPTransport.swift
                // does the same (`attestedModelName ?? provider.model`, release/1.1.2 b1231b3e). Since sendgate 0.9.3 (iOS,
                // a3dd736e here) a key comes only with a non-empty model_name that matches the requested id case-blind, so the
                // fallback differs from the attested name at most in case, and only for a record built without the field.
                val sealed = e2eeV4SealedBody(plaintextBody, codec.peer, teeContext.attestation.attestedModelName ?: model, headers)
                bodyToSend = sealed.body; headers.putAll(sealed.headers); v4Session = sealed.session
            } else {
                val (sealed, e2eeHeaders) = e2eeSealedBody(plaintextBody, codec, headers)
                bodyToSend = sealed; headers.putAll(e2eeHeaders)
            }
            isE2EEActive = true
        }
        val prettyBody = String(plaintextBody, Charsets.UTF_8)
        // What ACTUALLY went out. Only meaningful when sealing changed the bytes.
        val sealedBody = if (isE2EEActive) String(bodyToSend, Charsets.UTF_8) else null

        // 4. One plain request.
        val request = Request.Builder().url(endpoint).post(bodyToSend.toRequestBody("application/json".toMediaType()))
            .apply { headers.forEach { (k, v) -> header(k, v) } }.build()

        val sentEffort = effortFields() != null
        // A stop cancels the call itself. `execute()` and the stream read block this thread, so the coroutine's
        // cancellation never reached them: a request stopped while the provider held it kept going, and its reply
        // arrived after the stop (and was billed). The watcher is a sibling suspended on another IO thread; its
        // finally runs the moment the turn is cancelled, and OkHttp's cancel fails the blocked read with an IOException.
        // A sealed request arms its near.ai model HERE, as it is handed to the network and before any reply can exist: a send that
        // errors or is stopped before a reply counts too (1.1.1 audit B1 read, iOS). Never for a plain one: no context,
        // or a record with no usable key, has no codec. It adds no byte to the request; it writes one model id to the preferences.
        if (isE2EEActive) teeContext?.noteSealedRequest()
        val refusalsBefore = gatewayPin?.refusals ?: 0
        val call = sendClient.newCall(request)
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val watcher = launch { try { awaitCancellation() } finally { if (!finished.get()) call.cancel() } }
        try { call.execute().use { response ->
            // Headers in: DNS, TLS and the server's queue are behind us; what follows is the model.
            val responseAt = java.time.Instant.now()
            onResponse()
            if (response.code >= 400) {
                val errorBody = runCatching { response.body.string() }.getOrNull()
                // `unsupported_encryption_version` is an ordinary error here: unauthenticated, never sent by near.ai on chat, so only a
                // forger sends it. It fails the turn with the card every 400 gets and nothing is re-sent (iOS).
                if (sentEffort && ReasoningEffort.isRefusal(response.code, errorBody)) throw EffortRefused()
                throw LlmError(LlmError.Source.Provider(providerName), LlmError.apiErrorMessage(errorBody ?: "", response.code, providerName), httpStatus = response.code,
                    url = endpoint, requestHeaders = headers, requestBodyJson = prettyBody, responseBody = errorBody)
            }
            val source = response.body.source()
            StreamTimeouts.startStream(source, streamIdleMs)   // from here, a gap of streamIdleMs ends the stream
            val parser = SseStreamParser()
            // A sealed turn's reply is opened whole, strictly (E2EE v3), before the parser sees it: a protected field of the wrong type or
            // one that does not open fails the turn. The parser never sees ciphertext. Nothing here ever sends the request again.
            val opener = if (isE2EEActive && v4Session == null) codec?.let { E2EEReplyOpener(it.peer) } else null
            // v4: every frame opens in order and the stream is complete only after an authenticated encrypted_end (iOS design notes (not published), E2EE v3,
            // "v4 on the send path"): a plaintext chunk, a v3 reply, a missing end or any other SSE field fails the turn.
            val v4Opener = v4Session?.let { E2EEV4StreamOpener(it) }
            fun decryptionFailed() = LlmError(LlmError.Source.Provider(providerName),
                "the encrypted answer couldn't be decrypted, so it isn't shown. try again. if it keeps happening, re-verify from the lock icon.",
                url = endpoint, requestHeaders = headers, requestBodyJson = prettyBody, underlyingError = E2EEError.DecryptionFailed)

            // Elision runs HERE, on the stream, so raw markup never reaches the UI even for a beat.
            val elision = StreamingMarkupElision(enabled = tools.isNotEmpty())
            val raw = StringBuilder()
            val reasoning = StringBuilder()
            var finishReason: String? = null
            var endedWithoutDone = false
            var sawDoneLine = false
            // Raw response text for signature content binding: near.ai signs sha256 over the response lines re-joined
            // with "\n" (streaming) or the whole raw body (non-streaming) — captured exactly as received, blank
            // SSE separator lines included.
            val rawResponseText = StringBuilder()
            val isSSE = (response.header("Content-Type") ?: "").contains("text/event-stream")

            // One text write per network read, not per delta (backlog #51, SealedStreamCadenceTest). Each onPartial is a transcript
            // state write and a recomposition. The plain path used to write a burst's deltas microseconds apart, and the main thread's
            // StateFlow collector conflated them. The sealed path opens each frame before its write, so the same burst reached the
            // main thread once per delta: scrolling stuttered on near.ai only, and worse the further the phone fell behind. The write
            // waits until the socket's buffer holds no further complete line, the moment the next read would wait on the network.
            // So a slow stream still draws every read, a burst draws once, and the decrypt's cost no longer sets the cadence. The
            // text, its order and the stream's end are unchanged. Every exit flushes, so text already opened is never held back.
            var partialPending = false
            fun flushPartial() { if (partialPending) { partialPending = false; onPartial(elision.visibleContent) } }

            fun handle(event: SseEvent) {
                when (event) {
                    is SseEvent.Content -> {
                        raw.append(event.text)
                        val visible = elision.append(event.text)
                        if (visible.isNotEmpty()) partialPending = true
                    }
                    is SseEvent.Reasoning -> reasoning.append(event.text)
                    is SseEvent.Finish -> finishReason = event.reason
                    is SseEvent.ToolCallFragment -> Unit   // assembled by the parser
                    SseEvent.Done -> Unit
                }
            }

            if (isSSE) try {
                // Lines, not fixed byte blocks: decoding an arbitrary slice as UTF-8 splits multi-byte codepoints.
                while (true) {
                    // The next line is not here yet: this read is done, so draw what it brought before waiting on the network.
                    if (source.buffer.indexOf('\n'.code.toByte()) < 0L) flushPartial()
                    val line = source.readUtf8Line() ?: break
                    rawResponseText.append(line).append('\n')
                    // inference-sdk #169: the stream ends at [DONE]; under E2EE nothing after that line is opened or parsed (its blank
                    // line still reaches the parser, which is what ends the event and the loop).
                    var toParse: String? = line
                    if (v4Opener != null && line.isNotEmpty()) {
                        toParse = if (sawDoneLine) null else try { openV4SSELine(line, v4Opener) } catch (_: E2EEV4Error) { throw decryptionFailed() }
                        if (toParse != null && toParse.removePrefix("data: ").trim() == "[DONE]") sawDoneLine = true
                    } else if (opener != null && line.isNotEmpty()) {
                        toParse = if (sawDoneLine) null else try { opener.openSSELine(line) } catch (_: E2EEError) { throw decryptionFailed() }
                        if (toParse != null && toParse.startsWith("data: ") && toParse.removePrefix("data: ").trim() == "[DONE]") sawDoneLine = true
                    }
                    if (toParse == null) continue
                    for (event in parser.consume(toParse + "\n")) handle(event)
                    // Stop after the [DONE] *event*, not the [DONE] line: the trailing blank line is in the signed
                    // payload. A keep-alive server never closes; once the terminator is in the text we can leave.
                    if (parser.sawDone && rawResponseText.endsWith("\n\n")) break
                }
                // v4: complete only after an authenticated encrypted_end.
                if (v4Opener != null) try { v4Opener.finish() } catch (_: E2EEV4Error) { throw decryptionFailed() }
                // Stream closed right after `data: [DONE]\n` with no terminator. The signed form still includes the event's blank line.
                if (parser.sawDone && !rawResponseText.endsWith("\n\n")) rawResponseText.append('\n')
                // Stream ended without [DONE]: flush whatever the parser still buffers. A final record with no trailing blank line is
                // opened (above) and read like any other (iOS design notes (not published), E2EE v3, "Stream end"): its content, reasoning and finish reach the turn.
                endedWithoutDone = !parser.sawDone
                if (!parser.sawDone) for (event in parser.consume("\n\n")) handle(event)
            } finally {
                // The end, a stop, or a failure. Text opened before a later frame failed was already authenticated frame by
                // frame, and the per-delta writes showed it before this change. The flush keeps that: a failed open throws
                // after this and still fails the turn.
                flushPartial()
            } else {
                // Non-streaming JSON (E2EE servers force stream=false; also any provider that ignores the stream flag).
                val body = source.readUtf8()
                rawResponseText.append(body)
                val opened = if (v4Session != null) {
                    try {
                        val outer = json.parseToJsonElement(body) as? JsonObject ?: throw E2EEV4Error.BadFrame
                        json.encodeToString(JsonObject.serializer(), E2EEV4.openResponse(outer, v4Session))
                    } catch (_: E2EEV4Error) { throw decryptionFailed() } catch (_: kotlinx.serialization.SerializationException) { throw decryptionFailed() }
                } else if (opener == null) body else runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                    ?.let { try { json.encodeToString(JsonObject.serializer(), opener.openChat(it, streaming = false)) } catch (_: E2EEError) { throw decryptionFailed() } } ?: body
                val out = consumeNonStreamingResponse(opened, parser, headers, prettyBody)
                out.content?.let { raw.append(it); elision.append(it) }
                out.reasoning?.let { reasoning.append(it) }
                finishReason = out.finishReason
                if (raw.isNotEmpty() && parser.toolCalls.isEmpty()) onPartial(elision.visibleContent)
            }
            elision.finish().takeIf { it.isNotEmpty() }?.let { onPartial(elision.visibleContent) }
            lastRawTranscript = rawResponseText.toString()

            // Structured calls are the primary path; text recovery is the fallback for models that answer with markup regardless.
            val structured = parser.toolCalls.filterValues { it.name.isNotEmpty() }
            val textCalls = if (structured.isEmpty()) ToolCallFormat.parseAny(raw.toString(), tools.map(GenerationEngine::recoverySpec)) else emptyMap()

            // 5. The signature covers this round's request/response pair. Under E2EE the signer may hash either
            // the wire (encrypted) or plaintext request body — offer both candidates.
            val exchange = SignedExchange(if (isE2EEActive) listOf(bodyToSend, plaintextBody) else listOf(bodyToSend), lastRawTranscript)
            val ctx = teeContext
            val chatID = parser.chatCompletionId
            lastChatCompletionId = chatID
            val verify: (suspend () -> ResponseVerification?)? = if (ctx == null || chatID == null) null else {
                { TEESignatureVerifier.verify(chatID, ctx.attestation, exchange = exchange,
                    fetchSignature = { id, algo -> fetchSignature(ctx, id, algo) }, sleepMs = sleepMs) }
            }

            TurnResult(
                content = elision.visibleContent,
                reasoning = reasoning.toString(),
                toolCalls = structured.ifEmpty { textCalls },
                isTextBasedToolCall = structured.isEmpty() && textCalls.isNotEmpty(),
                wasTruncated = finishReason == "length",
                finishReason = finishReason, endedWithoutDone = endedWithoutDone,
                completionTokens = parser.completionTokens,
                report = TurnReport(url = endpoint, requestHeaders = headers, requestBodyJson = prettyBody, sealedBodyJson = sealedBody,
                    isE2eeActive = isE2EEActive, verify = verify,
                    firstTokenAt = parser.firstDeltaAt, firstVisibleTokenAt = parser.firstVisibleAt, responseAt = responseAt,
                    promptTokens = parser.promptTokens, cachedPromptTokens = parser.cachedPromptTokens,
                    // Input-token accounting. Skipped under E2EE, where the sent-size estimate would be measuring ciphertext.
                    promptBudget = if (isE2EEActive) null else parser.promptTokens?.let { PromptBudget(PromptBudget.estimateSentTokens(messages), it) },
                    providerName = providerName),
            )
        } } catch (e: java.io.IOException) {
            // The pin refused THIS request's connection: the guard's own GatewayPinRefused is in the failure (its cause chain or
            // suppressed list), and nothing was sent (C1b). The counter alone is not enough (audit INFO on 8b41d7c8): another call
            // on the same pin can be refused while this one, already sent, fails mid-stream; that failure passes through as it is
            // (iOS GatewayPin.transportError). Both must hold: the counter moved during this request and the refusal is in hand.
            if (gatewayPin != null && gatewayPin.refusals > refusalsBefore && carriesPinRefusal(e)) throw LlmError(LlmError.Source.Provider(providerName),
                GatewayPinRefused.USER_MESSAGE, url = endpoint, underlyingError = GatewayPinRefused())
            if (call.isCanceled()) throw kotlinx.coroutines.CancellationException("stopped").apply { initCause(e) }
            throw e
        } catch (_: EffortRefused) {
            // Sent again without it: bodyFields now returns null for this model. The whole turn is rebuilt from the
            // plaintext messages, so a sealed request is sealed afresh by a new codec, never the first one's bytes.
            effort?.let { ReasoningEffort.noteRefused(it.provider) }
            runTurn(messages, includeTools, tools, onResponse, onPartial)
        } finally {
            finished.set(true); watcher.cancel()
        }
    }

    /** Whether [e] is, or carries in its causes or suppressed exceptions, the [GatewayPinRefused] the pin's guard threw. */
    private fun carriesPinRefusal(e: Throwable): Boolean {
        val seen = HashSet<Throwable>()
        fun walk(t: Throwable?): Boolean {
            if (t == null || !seen.add(t)) return false
            if (t is GatewayPinRefused) return true
            return walk(t.cause) || t.suppressed.any { walk(it) }
        }
        return walk(e)
    }

    /** The effort field was refused; caught one level up, never surfaced. */
    private class EffortRefused : Exception()


    /**
     * `GET <gateway>/signature/{id}?model=&signing_algo=` — the gateway stores the GPU node's signature; direct nodes do
     * not reliably sign. The algo is always explicit, the server default may change (the SDK calls ECDSA "legacy"); which
     * one is asked first is TEESignatureVerifier's call (iOS).
     */
    internal suspend fun fetchSignature(ctx: TeeContext, chatID: String, algo: String): Pair<Int, ByteArray> = withContext(Dispatchers.IO) {
        val url = (ctx.baseUrl.trimEnd('/') + "/signature/$chatID").toHttpUrl().newBuilder()
            .addQueryParameter("model", ctx.model).addQueryParameter("signing_algo", algo).build()
        val b = Request.Builder().url(url).get()
        if (ctx.apiKey.isNotEmpty()) b.header("Authorization", "Bearer ${ctx.apiKey}")
        // the key goes to the gateway: on the pinned client, like the chat request (1.2.0)
        sendClient.newCall(b.build()).execute().use { it.code to it.body.bytes() }
    }

    // MARK: - Request construction

    private fun makeBody(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>): ByteArray {
        val body = LinkedHashMap<String, JsonElement>()
        body["model"] = JsonPrimitive(model)
        body["messages"] = JsonArray(messages.map { it.toJson() })
        body["stream"] = JsonPrimitive(true)
        body["stream_options"] = JsonObject(mapOf("include_usage" to JsonPrimitive(true)))
        if (includeTools && tools.isNotEmpty()) {
            // FLATTENED, as HTTPTransport does on iOS: a `$ref`/`$defs` schema rendered into a small model's prompt
            // makes it hallucinate the argument shape. See GenerationEngine.flattenedToolSchema.
            body["tools"] = wireTools(tools)
            body["tool_choice"] = JsonPrimitive("auto")
        }
        // A whole number must serialize as an integer: JSONSerialization writes Double(512) as `512`, but a Kotlin
        // Double prints `512.0`, which near.ai rejects for max_tokens (HTTP 400, observed live 2026-09-03).
        for ((key, value) in extraParams) body[key] = when (value) {
            "true" -> JsonPrimitive(true); "false" -> JsonPrimitive(false)
            else -> value.toLongOrNull()?.let { JsonPrimitive(it) } ?: value.toDoubleOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(value)
        }
        // A key the person set in the provider's extra parameters wins.
        effortFields()?.forEach { (k, v) -> if (k !in body) body[k] = v }
        // The title request's cap, last: it replaces any max_tokens above (iOS: `if let maxTokens { body["max_tokens"] = maxTokens }`)
        maxTokens?.let { body["max_tokens"] = JsonPrimitive(it) }
        return json.encodeToString(JsonObject.serializer(), sortedKeys(JsonObject(body)) as JsonObject).toByteArray(Charsets.UTF_8)
    }

    /** The reasoning fields this request carries: the title request's lowest level ignores developer mode's pick (iOS effortFields). */
    private fun effortFields(): Map<String, JsonElement>? =
        if (lowestEffort) effort?.let { it.effort.bodyFields(it.provider, chosen = null) } else effort?.bodyFields()

    /**
     * SORTED KEYS, at every depth (iOS, `.sortedKeys`; the conformance rule pm approved 2026-10-22): a chat
     * request's body is a pure function of the turn, so two sends of the same history are the same bytes and send N+1's
     * messages extend send N's byte for byte — the prefix a provider's prompt cache matches. iOS 57 serialized Swift
     * dictionaries, whose order is seeded per process: 52 different tool orders in 60 requests, and Fireworks GLM never
     * cached a chat's next send while tools were offered. Android's maps kept insertion order and were stable already;
     * sorting makes the order a rule instead of an accident of how each object was built.
     */
    private fun sortedKeys(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.entries.sortedBy { it.key }.associate { (k, v) -> k to sortedKeys(v) })
        is JsonArray -> JsonArray(e.map { sortedKeys(it) })
        else -> e
    }

    // MARK: - Non-streaming responses

    private class NonStreaming(val content: String?, val reasoning: String?, val finishReason: String?)

    /** Feeds a complete (non-SSE) chat-completion JSON into the parser state so the finish path is identical to streaming. */
    private fun consumeNonStreamingResponse(body: String, parser: SseStreamParser, headers: Map<String, String>, prettyBody: String): NonStreaming {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        val choice = root?.get("choices")?.let { runCatching { it.jsonArray.firstOrNull()?.jsonObject }.getOrNull() }
            ?: throw LlmError(LlmError.Source.Provider(providerName), "$providerName sent an answer teemoon couldn't read.", url = endpoint, requestHeaders = headers, requestBodyJson = prettyBody, responseBody = body)
        // The same fields the streaming path would have carried in deltas — ids, usage, and the fields a sealed reply's opener already opened.
        (root["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { parser.chatCompletionId = it }
        (root["usage"] as? JsonObject)?.let { u -> runCatching { u["completion_tokens"]?.jsonPrimitive?.content?.toInt() }.getOrNull()?.let { parser.completionTokens = it } }
        val message = choice["message"] as? JsonObject ?: JsonObject(emptyMap())
        // Thinking tokens, under whichever key this server uses — the reasoning-only fallback has to work when the server ignores `stream`.
        val reasoning = SseStreamParser.reasoningChunk(message)?.let { (_, text) -> text }
        val content = (message["content"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
        val finish = (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull
        if (finish == "tool_calls") {
            // Replay the structured calls through the parser as one delta, so assembly follows the streaming rules.
            val calls = (message["tool_calls"] as? JsonArray) ?: JsonArray(emptyList())
            val replay = JsonObject(mapOf("choices" to JsonArray(listOf(JsonObject(mapOf("delta" to JsonObject(mapOf("tool_calls" to JsonArray(calls.mapIndexed { i, tc ->
                val o = tc.jsonObject; JsonObject(o + ("index" to (o["index"] ?: JsonPrimitive(i)))) })))))))))
            parser.consume("data: " + json.encodeToString(JsonObject.serializer(), replay) + "\n\n")
        }
        return NonStreaming(content, reasoning, finish)
    }

    // MARK: - E2EE sealing (fail-closed)

    /**
     * Seals one request body for an E2EE turn and returns it with the codec's
     * headers. Both failure modes — encryption THROWING, and
     * `encryptedBodyIfChanged` returning null because the body came back
     * unchanged (a parse failure inside `encryptRequestBody`) — become a thrown
     * [LlmError], so a caller can never fall back to sending the plaintext body
     * under an E2EE promise. Internal so the regression tests can drive each mode.
     */
    internal fun e2eeSealedBody(plaintextBody: ByteArray, codec: E2EEStreamCodec, headers: Map<String, String> = emptyMap()): Pair<ByteArray, Map<String, String>> {
        // Mode 0: a request that goes anywhere but chat completions, carries a key outside the allow-list (B14), or would
        // ask for a reply field in the clear is not sealed at all — the same refusal, nothing on the wire.
        val path = runCatching { endpoint.toHttpUrl().encodedPath }.getOrNull()
        val sealable = runCatching { isSealable(json.parseToJsonElement(String(plaintextBody, Charsets.UTF_8))) }.getOrDefault(false)
        if (path?.endsWith(SEALED_PATH_SUFFIX) != true || !sealable) throw encryptionFailedError(headers, plaintextBody, E2EEError.EncryptionFailed)
        val sealed = try { codec.encryptedBodyIfChanged(plaintextBody) } catch (e: Exception) {
            // Mode 1: encryption itself threw (bad key, RNG failure, …).
            throw encryptionFailedError(headers, plaintextBody, e as? E2EEError ?: E2EEError.EncryptionFailed)
        }
        // Mode 2: the body came back byte-identical — nothing was sealed.
        if (sealed == null) throw encryptionFailedError(headers, plaintextBody, E2EEError.EncryptionFailed)
        return sealed to codec.headers
    }

    /**
     * Seals the whole chat body as v4 under [modelId], the attested id (v4 refuses aliases: cloud-api `model_alias_rejected`). Fails
     * closed like v3: a body outside the allow-list, another path, or a seal that throws sends nothing.
     */
    internal fun e2eeV4SealedBody(plaintextBody: ByteArray, peer: E2EEPeer, modelId: String, headers: Map<String, String> = emptyMap()): E2EEV4SealedRequest {
        val path = runCatching { endpoint.toHttpUrl().encodedPath }.getOrNull()
        val parsed = runCatching { json.parseToJsonElement(String(plaintextBody, Charsets.UTF_8)) }.getOrNull()
        if (path != E2EEV4.CHAT_PATH || parsed == null || !isSealable(parsed)) throw encryptionFailedError(headers, plaintextBody, E2EEError.EncryptionFailed)
        val inner = JsonObject((parsed as JsonObject) + ("model" to JsonPrimitive(modelId)))
        return try { E2EEV4.sealChat(inner, peer) } catch (e: Exception) {
            throw encryptionFailedError(headers, plaintextBody, e as? E2EEError ?: E2EEError.EncryptionFailed)
        }
    }

    /**
     * One v4 SSE line, opened into a plaintext `data:` line for the parser; null for nothing to parse (a comment, the end frame).
     * Any other SSE field, a plaintext chunk or an abort throws.
     */
    private fun openV4SSELine(line: String, opener: E2EEV4StreamOpener): String? {
        if (line.startsWith(":")) return null
        if (!line.startsWith("data:")) throw E2EEV4Error.UnexpectedOuter("sse")
        val payload = line.removePrefix("data:").removePrefix(" ")
        return when (val frame = opener.open(payload)) {
            null -> "data: [DONE]"
            is E2EEV4StreamOpener.Frame.End -> null
            is E2EEV4StreamOpener.Frame.Event -> "data: " + json.encodeToString(JsonObject.serializer(), frame.chunk)
        }
    }

    private fun encryptionFailedError(headers: Map<String, String>, plaintextBody: ByteArray, cause: E2EEError) = LlmError(
        LlmError.Source.Provider(providerName),
        "the request couldn't be encrypted, so it wasn't sent. try again. if it keeps happening, re-verify from the lock icon.",
        url = endpoint, requestHeaders = headers, requestBodyJson = String(plaintextBody, Charsets.UTF_8), underlyingError = cause)

    private fun Map<String, Any>.toJson(): JsonElement = JsonObject(mapValues { (_, v) -> v.toJson() })

    private fun Any?.toJson(): JsonElement = when (this) {
        null -> JsonNull
        is String -> JsonPrimitive(this)
        is Boolean -> JsonPrimitive(this)
        is Number -> JsonPrimitive(this)
        is Map<*, *> -> JsonObject(entries.associate { (k, v) -> k.toString() to v.toJson() })
        is List<*> -> JsonArray(map { it.toJson() })
        else -> JsonPrimitive(toString())
    }
}
