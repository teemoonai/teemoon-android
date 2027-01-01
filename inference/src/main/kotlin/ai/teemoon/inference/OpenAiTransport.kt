// ports: teemoon/Inference/HTTPTransport.swift (iOS v1.3.2) — REBUILD (§5.3) over OkHttp
//        + 6c364e33: a sealed request arms its near.ai model as it goes to the network (TeeContext.noteSealedRequest)
//        + the reasoning-effort fields of 3d561c4 (sha not bumped: c238886 and c76f3bd sit between and are not audited here)
//        + the 600 s header wait / 240 s stream idle of 8780c32 (StreamTimeouts)
//        + onResponse at the response headers, for the provider wait of 9e090f8
//        + ad960c7: a model that 400s on the effort field is asked once more without it; a key the person set in
//          the provider's extra parameters wins over the effort fields
//        + d623299c: return_prompt_token_ids and return_meta_info join the plaintext-reply keys a sealed request refuses
//          (sha not bumped: the HTTPTransport.swift commits between are not audited here)
//        + 4375a385 + 6e99966d: a sealed body's keys are an allow-list, numeric sampling keys only as numbers
//        + e337b78a (iOS feat/e2ee-v3, spec teemoon-ios docs/E2EE_V3.md (iOS, not in its public tree)): a sealed turn's reply is opened whole and strictly by E2EEReplyOpener
//          before the parser sees it, nothing after [DONE] is opened (inference-sdk), and no answer sends the request again under
//          v2 or plaintext (sha not bumped: the HTTPTransport.swift commits between are not audited here)
//        + dad52376 (iOS release/1.1.1 only, never shipped; brought to 1.2.0 from Android 549e6415): the chat request rides
//          a connection pinned to the gateway's attested key (NearWire); a refusal is the "nothing was sent" LlmError;
//          1.2.0 (iOS's 1.2.0 spec): /signature/{id} rides the same pin, and a test's base client is pinned too
//        + 35ee06f2 (iOS release/1.1.2, merge b4ada7f6; red 9f488328; TLA+ E2EEVersion a2653bdb; E2EE v4 slice 2): a sealed near.ai send
//          goes out as v4 and its reply opens only as v4; the request names the attested model id
//          (teemoon-ios docs/E2EE_V3.md (iOS, not in its public tree), "v4 on the send path")
//        + 02b74841 (iOS release/1.1.2, merge d26d1b8a; and release):
//          no v4-to-v3 fallback. HTTP 400 `unsupported_encryption_version` is unauthenticated, so it fails the turn like any other 400:
//          nothing is re-sent, nothing v3 leaves, the next send is v4 (sendgate.json 0.9.4 encryptionVersion)
//        + 06156a14 (1.2.0 chat titles): optional maxTokens and lowestEffort, null/false for every turn (turn bodies unchanged)
//        + android leads (docs/SDK_ADOPTION.md step 7, 2026-12-22; iOS port pending (1.2.2)): near.ai's shared SDK seals and opens (E2EESeal.kt)
//        + android-only (no Swift source): one text write per network read, not per delta (SealedStreamCadenceTest;
//          docs/ANDROID_NATIVE.md, "A stream draws once per network read")
//        + iOS port pending (1.2.2) (teemoon-ios docs/ANTHROPIC_MESSAGES.md §6): the Messages API as a second wire format
//          beside OpenAI-compatible, a switch at each format-specific step (path, auth, body, parser, turn end), not a fork. The
//          wire is read from the URL the place handed over (Provider.wireFormatOf); it never seals and never carries a TEE context.
//
// The remote transport: one OpenAI-compatible chat/completions round-trip, or one Anthropic Messages round-trip
// (`<base>/messages`, x-api-key + anthropic-version, AnthropicMessagesRequest's body, AnthropicStreamDecoder behind the same parser).
//
// Per turn, in order:
//   1. wire-format request construction (messages, tools, extraParams)
//   2. auth (Bearer or provider-specific header)
//   3. optional E2EE sealing of the whole body, v4, by near.ai's shared SDK (E2EEPeer.seal)
//   4. one plain request; SSE parsing via SseStreamParser (a sealed reply is
//      opened event by event first, SealedChat.open — one that does not open
//      FAILS the stream, it is never rendered as message content), or direct
//      JSON handling when the server responds non-streaming
//   5. a `verify` closure that will check the TEE response signature
//
// Everything past that — executing tool calls, chaining rounds, coercing
// arguments — is GenerationEngine.
package ai.teemoon.inference

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ai.teemoon.confidential.SignatureHolds
import ai.teemoon.confidential.SignatureHoldCopy
import ai.teemoon.confidential.SignatureHold
import ai.teemoon.providers.CredentialHeaders
import ai.teemoon.providers.Provider
import ai.teemoon.providers.TeemoonHttp

import ai.teemoon.confidential.E2EEError
import ai.teemoon.confidential.E2EEPeer
import ai.teemoon.confidential.NearEncryption
import ai.teemoon.confidential.StaleModelKey
import ai.teemoon.confidential.SealedChat
import ai.teemoon.confidential.ResponseVerification
import ai.teemoon.confidential.SignedExchange
import ai.teemoon.confidential.TEESignatureVerifier
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.GatewayPinRefused
import ai.teemoon.confidential.NearWire
import ai.teemoon.confidential.RetryAfter
import ai.teemoon.confidential.SealRevoked
import ai.teemoon.confidential.Protection
import ai.teemoon.confidential.SendPermit
import ai.teemoon.confidential.pinnedFingerprint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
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
import kotlin.time.Duration.Companion.milliseconds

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
 * (found in port review). readTimeout carries the idle bound; callTimeout is off.
 *
 * TWO IDLE BOUNDS SINCE iOS. The client's readTimeout is the wait for HEADERS, 600 s: NVIDIA's free
 * endpoint holds a queued model's request 253–282 s before the first byte, and the old 240 failed requests that were
 * only queued. Once headers are in, the body source is narrowed to [streamIdleMs] (240 s) — a stream that stops is
 * still dead after four minutes (StreamTimeouts).
 */
class OpenAiTransport(
    permit: SendPermit,
    client: OkHttpClient? = null,
    /** What this turn's near.ai requests go out on, instead of the app's own (tests: a stand-in for the network). */
    nearWire: NearWire? = null,
    /** Sleep seam for the signature verifier's waits. */
    private val sleepMs: suspend (Long) -> Unit = { delay(it) },
    /** null sends the provider's default. See [ReasoningEffort]. */
    private val effort: ReasoningEffort.For? = null,
    /** Per-thread routing hint for a provider's prompt cache. See [SessionAffinity]. */
    private val affinityID: String? = null,
    /** The longest gap between bytes once headers are in (StreamTimeouts; tests shorten it). */
    private val streamIdleMs: Long = StreamTimeouts.STREAM_IDLE_MS,
    /** Ends a reply that has words and says nothing more (StreamTimeouts.Progress; tests shorten it). */
    private val newProgress: () -> StreamTimeouts.Progress = { StreamTimeouts.Progress() },
    /**
     * Set only by the title request (ChatTitleRequest; iOS HTTPTransport.maxTokens): a turn sends none, and adding a
     * key moves every turn's bytes and its prompt cache. Wins over a place's extra parameter and over Think Harder's cap.
     */
    private val maxTokens: Int? = null,
    /** The title request's lowest level: ignores developer mode's pick ([ReasoningLevel.chosen]) (iOS lowestEffort). */
    private val lowestEffort: Boolean = false,
    /** Reasoning begins, at the request's start or after words: it never reaches `onPartial`, so only this says that the model is thinking. */
    private val onReasoningStarted: () -> Unit = {},
    /** The model finished its answer and asked for no tool ([StreamCallbacks.onReplyFinished]). */
    private val onReplyFinished: () -> Unit = {},
    /** The setup has the model, address and key this request went out with: once not, nothing more is read or asked for with them behind the turn. */
    private val setupStands: () -> Boolean = { true },
    /** Places held after a wrong reply signature. Every request to near.ai asks here, whoever built the transport. */
    private val signatureHolds: SignatureHolds = SignatureHolds.shared,
) : GenerationTransport {
    private val endpoint: String = permit.place.chatCompletionsUrl
    private val model: String = permit.place.model
    private val apiKey: String? = permit.apiKey
    private val authHeaderName: String? = permit.place.authHeaderName
    private val extraParams: Map<String, String> = permit.place.extraParams
    private val providerName: String = permit.place.name
    private val wireFormat: Provider.WireFormat = Provider.wireFormatOf(endpoint)
    private val anthropicThinking: AnthropicMessagesRequest.Thinking = AnthropicMessagesRequest.thinking(permit.place)
    private val teeContext: TeeContext? = permit.seal?.context
    private var peer: E2EEPeer? = permit.seal?.peer

    init { require(permit.protection !is Protection.OnDevice) { "a message for the phone's own model never goes to the network" } }
    // the header this key goes out under, registered before any turn, so a card copied before the first request masks it
    init { if (!apiKey.isNullOrBlank()) authHeaderName?.let(CredentialHeaders::register) }

    private val json = Json { ignoreUnknownKeys = true }
    // `client` is a test's stand-in for the network. A turn with a TEE context sends EVERY request of it, the chat request and
    // /signature/{id}, which carries the API key, on near.ai's shared SDK's transport ([NearWire]), pinned to the gateway's attested key
    // (1.2.0; null only after "send anyway" on the ask about a gateway with no evidence). Never on the plain client.
    // A near.ai place that attests nothing (a model it runs elsewhere, its Messages path) has no context: its key rides the plain client
    // below, to a gateway nobody verified (docs/ANDROID_NATIVE.md, "What the gateway pin does not cover").
    private val client: OkHttpClient = client ?: chatClient()
    private val gatewayPin: String? = teeContext?.pinnedFingerprint
    private val nearWire: NearWire? = if (teeContext == null) null else nearWire ?: client?.let { NearWire.over(it) } ?: sharedNearWire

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
        /** Sampling parameters a sealed body may carry, only as a JSON number (iOS, B14 option 1). conformance: `numericTopLevelKeys`. */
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
        const val SEALED_PATH = "/v1/chat/completions"
        /** The reasons that end a reply, and those that end it for the person too (a server may send an empty or unknown one with every chunk). */
        private val FINISHED = setOf("stop", "length", "content_filter", "tool_calls")
        private val OVER = setOf("stop", "length")
        private val DONE_BYTES = "data: [DONE]\n\n".toByteArray()

        private fun keysAtAnyDepth(e: JsonElement): Set<String> = when (e) {
            is JsonObject -> e.keys + e.values.flatMap { keysAtAnyDepth(it) }
            is JsonArray -> e.flatMap { keysAtAnyDepth(it) }.toSet()
            else -> emptySet()
        }

        /** The Messages echo key never reaches an OpenAI body (one engine runs one transport; this pins it). */
        fun withoutPrivateKeys(messages: List<Map<String, Any>>): List<Map<String, Any>> =
            messages.map { m -> if (AnthropicMessagesRequest.PRIVATE_BLOCKS_KEY in m) m - AnthropicMessagesRequest.PRIVATE_BLOCKS_KEY else m }

        /** With plain lines before [DONE], a signature whose request fits and whose reply does not. A request that does not fit stays a mismatch. */
        internal fun saysNothing(verdict: ResponseVerification) = ((verdict as? ResponseVerification.Unverified)?.reason as? ResponseVerification.UnverifiedReason.ContentMismatch)?.onlyResponse == true

        /** The person wants something else: no finished sealed reply's last bytes are read any longer ([SealedReplyReads.finishQuietly]). */
        fun endQuietReads() = SealedReplyReads.endAll()

        /** The process's near.ai connections: kept between turns, one pool per pinned key. */
        private val sharedNearWire: NearWire by lazy { NearWire.over(chatClient()) }

        /** The chat client: connect 15 s, the wait for headers (and for the upload), and no total bound. */
        fun chatClient(): OkHttpClient = TeemoonHttp.builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(StreamTimeouts.HEADER_WAIT_MS, TimeUnit.MILLISECONDS)   // the wait for headers; the stream's own bound is set on its source
            // The upload's idle bound is the header wait too, as iOS's timeoutIntervalForRequest covers both. OkHttp's default
            // is 10 s with no bytes moving, and an image turn carries the earlier images (4 × ~0.9 MB at 2048 px): on
            // a Pixel the fourth image message failed "SocketTimeoutException: timeout" on every retry,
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
    ): TurnResult = try {
        val sealedTo = peer
        if (sealedTo != null && teeContext != null) peer = teeContext.staleKeys.current(sealedTo, teeContext.attestation)
            ?: throw LlmError(LlmError.Source.Provider(providerName), E2EEError.EncryptionFailed.message.orEmpty(), url = endpoint, underlyingError = KeysSpent())
        once(messages, includeTools, tools, onResponse, onPartial)
    } catch (stale: StaleKey) {
        val context = teeContext ?: throw stale.answer
        val sealedTo = peer ?: throw stale.answer
        context.staleKeys.note(sealedTo.sealedKey, context.attestation)
        if (context.staleKeys.current(sealedTo, context.attestation) == null) throw stale.answer.because(KeysSpent())
        runTurn(messages, includeTools, tools, onResponse, onPartial)
    } catch (_: EffortRefused) {
        // Sent again without it: bodyFields now returns null for this model. The whole turn is rebuilt from the
        // plaintext messages, so a sealed request is sealed afresh, never the first one's bytes.
        effort?.let { ReasoningEffort.noteRefused(it.provider) }
        // The refusal was a wait like any other: whoever owns the turn reads again whether, and with what, it may go ([Resend]), back on the
        // owner's thread. Nobody's (a test's, a transport on its own): this transport's own once more.
        (currentCoroutineContext()[Resend]?.next?.invoke() ?: this).runTurn(messages, includeTools, tools, onResponse, onPartial)
    }

    private suspend fun once(
        messages: List<Map<String, Any>>,
        includeTools: Boolean,
        tools: List<Tool>,
        onResponse: () -> Unit,
        onPartial: (String) -> Unit,
    ): TurnResult = withContext(Dispatchers.IO) {
        val messagesWire = wireFormat == Provider.WireFormat.ANTHROPIC_MESSAGES
        // A saved key that is not one key (two on one line, from a version that stored them) is the provider's rejected key, with nothing sent: the key card asks for another
        if (!apiKey.isNullOrBlank() && !CredentialHeaders.isSendable(apiKey.trim(), endpoint)) throw LlmError(LlmError.Source.Provider(providerName),
            LlmError.providerMessage(401, providerName), httpStatus = 401, url = endpoint, underlyingError = ai.teemoon.providers.UnsendableKey())
        // The Messages wire is plain TLS on every host: a TEE context here would be a promise it cannot keep, so nothing is sent.
        if (messagesWire && teeContext != null) throw LlmError(LlmError.Source.Provider(providerName),
            "this place can't encrypt end to end, so nothing was sent.", url = endpoint, underlyingError = E2EEError.EncryptionFailed)
        var sealedChat: SealedChat? = null

        // 1. Wire-format request body (plaintext).
        val anthropicJson = if (messagesWire) anthropicBody(messages, includeTools, tools) else null
        val plaintextBody = anthropicJson?.let(AnthropicMessagesRequest::bytes) ?: makeBody(messages, includeTools, tools)

        // 2. Auth.
        val headers = LinkedHashMap<String, String>()
        headers["Content-Type"] = "application/json"
        if (messagesWire) {
            // x-api-key and anthropic-version only: no Authorization, no affinity, no anthropic-beta.
            for ((name, value) in AnthropicMessagesRequest.headers(apiKey.orEmpty().trim(), endpoint))
                if (name != "content-type" && !(name == "x-api-key" && value.isEmpty())) headers[name] = value
        } else {
            affinityID?.let { id -> SessionAffinity.header(endpoint)?.let { headers[it] = id } }
            CredentialHeaders.attach(headers, apiKey.orEmpty(), authHeaderName, endpoint)
        }

        // 3. E2EE sealing. `peer != null` means THIS turn promised sealing
        // (attested provider with an established E2EE peer), so a sealing
        // failure must fail CLOSED: throw before anything touches the wire.
        // The plaintext path below exists ONLY for `peer == null`
        // (non-attested providers, which must keep sending normally).
        var isE2EEActive = false
        var bodyToSend = plaintextBody
        val peer = peer
        if (peer != null && teeContext != null) {
            // v4, always: no server answer moves a send to another version (iOS). The model attestation JSON's model_name (the quote
            // does not bind it), else the requested id: iOS HTTPTransport.swift
            // does the same (`attestedModelName ?? provider.model`, release/1.1.2 b1231b3e). Since sendgate 0.9.3 (iOS,
            // a3dd736e here) a key comes only with a non-empty model_name that matches the requested id case-blind, so the
            // fallback differs from the attested name at most in case, and only for a record built without the field.
            val sealed = sealedChat(plaintextBody, peer, teeContext.attestation.attestedModelName ?: model, headers)
            bodyToSend = sealed.body; headers.putAll(sealed.headers); sealedChat = sealed
            isE2EEActive = true
        }
        val prettyBody = String(plaintextBody, Charsets.UTF_8)
        // What ACTUALLY went out. Only meaningful when sealing changed the bytes.
        val sealedBody = if (isE2EEActive) String(bodyToSend, Charsets.UTF_8) else null

        // 4. One plain request.
        val request = Request.Builder().url(endpoint).post(bodyToSend.toRequestBody("application/json".toMediaType()))
            .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        // The allowlist checks the headers ON THIS REQUEST, not a copy built beside it (1.2.2 security review): whatever this function
        // put on it is what is checked, so a header added above can never go out unchecked.
        anthropicJson?.let { body ->
            val violations = AnthropicMessagesRequest.violations(request.headers.names().associateWith { request.header(it).orEmpty() }, body)
            if (violations.isNotEmpty()) throw refusedBeforeTheWire(AnthropicMessagesRequest.Refused(violations))
        }
        // A key sent as x-api-key (this wire, or a place's own header of that name) follows no redirect: OkHttp drops only Authorization on a
        // cross-host hop, and a 307 re-sends the body (TeemoonHttp.forHeaders). The 3xx is then the answer, and fails the turn below.
        // The Messages wire follows none whatever its headers: a keyless Messages turn carries no x-api-key, and the
        // header test let a 307 re-send the whole conversation to another host.
        val noRedirects = messagesWire || request.headers.names().any { it.equals(TeemoonHttp.API_KEY_HEADER, ignoreCase = true) }
        // Every other send follows a redirect only within its own scheme, host and port (TeemoonHttp.sendStaysOnOrigin,
        // iOS port pending (1.2.2)): a 307 re-posted the whole conversation to the other host, and a 301 became a GET
        // whose reply was shown as the answer. A hop that would leave comes back as the 3xx itself, which fails the turn below.
        // A near.ai send follows none at all (NearWire; docs/SDK_ADOPTION.md).
        val callClient = if (noRedirects) client.newBuilder().followRedirects(false).followSslRedirects(false).build()
            else client.newBuilder().addNetworkInterceptor(TeemoonHttp.sendStaysOnOrigin).build()

        val sentEffort = !messagesWire && effortFields() != null
        // A stop cancels the call itself. `execute()` and the stream read block this thread, so the coroutine's
        // cancellation never reached them: a request stopped while the provider held it kept going, and its reply
        // arrived after the stop (and was billed). The watcher is a sibling suspended on another IO thread; its
        // finally runs the moment the turn is cancelled, and OkHttp's cancel fails the blocked read with an IOException.
        // A sealed request arms its near.ai model HERE, as it is handed to the network and before any reply can exist: a send that
        // errors or is stopped before a reply counts too (iOS). Never for a plain one: no context,
        // or a record with no usable key, has no peer. It adds no byte to the request; it writes one model id to the preferences.
        // THE LAST READ BEFORE THE NETWORK (1.2.2): the gate was read on the main thread before this body was built and sealed. If it
        // stopped holding since, the turn's owner left word on the context, and the request is refused here, before it arms anything
        // and before the call exists. A later request of the turn is refused only for a hard failure (TeeContext.refusalAtSeal).
        teeContext?.refusalAtSeal()?.let { throw LlmError(LlmError.Source.Provider(providerName), it.reason, url = endpoint, underlyingError = it) }
        val earlier = teeContext?.requestLeft == true
        // THE ONE GATE of a held place: every sender's every request passes here, before anything is armed or sent.
        val heldModel = model.takeIf { Provider.isNearAIHost(endpoint.toHttpUrlOrNull()?.host) }
        if (heldModel != null && !signatureHolds.admits(heldModel, currentCoroutineContext()[SignatureRelease]?.ticket))
            throw LlmError(LlmError.Source.Provider(providerName), if (earlier) SignatureHoldCopy.STOPPED else SignatureHoldCopy.REFUSED, url = endpoint)
        // handed back with this reply's verdict: what was already wrong when it left
        val wrongsBefore = heldModel?.let(signatureHolds::wrongs) ?: 0
        teeContext?.noteRequestLeaves()
        if (isE2EEActive) teeContext?.noteSealedRequest()
        /** What the answer's head and body are read from: the plain call's response, or the near.ai transport's reply. */
        class Answer(val status: Int, val header: (String) -> String?, val source: okio.BufferedSource?, val sealed: NearWire.Reply?, val hangUp: () -> Unit) {
            val contentType: String get() = header("Content-Type").orEmpty()
            suspend fun text(): String = source?.readUtf8() ?: java.io.ByteArrayOutputStream().also { all -> sealed!!.body.collect { all.write(it) } }.toString(Charsets.UTF_8)
        }
        suspend fun read(answer: Answer): TurnResult {
            // Headers in: DNS, TLS and the server's queue are behind us; what follows is the model.
            val responseAt = java.time.Instant.now()
            // "too busy" is no answer yet: the request may be tried again (BusyRetry), and what follows is not the model
            if (!BusyRetry.isBusy(answer.status)) onResponse()
            // a 3xx here is a redirect that was not followed (none on this wire, or one that would leave the origin): never an answer
            if (answer.status >= 400 || answer.status in 300..399) {
                val errorBody = try { answer.text() } catch (e: java.io.IOException) { null }
                // `unsupported_encryption_version` is an ordinary error here: unauthenticated, never sent by near.ai on chat, so only a
                // forger sends it. It fails the turn with the card every 400 gets and nothing is re-sent (iOS).
                if (sentEffort && ReasoningEffort.isRefusal(answer.status, errorBody)) throw EffortRefused()
                val stale = sealedChat?.sealedTo?.sealedKey?.encryption == NearEncryption.POST_QUANTUM && StaleModelKey.says(answer.status, errorBody)
                val failed = LlmError(LlmError.Source.Provider(providerName), LlmError.apiErrorMessage(errorBody ?: "", answer.status, providerName), httpStatus = answer.status,
                    url = endpoint, requestHeaders = headers, requestBodyJson = prettyBody, responseBody = errorBody,
                    retryAfter = RetryAfter.read(answer.header("Retry-After-Ms"), answer.header("Retry-After"), System.currentTimeMillis()))
                throw if (stale) StaleKey(failed) else failed
            }
            answer.source?.let { StreamTimeouts.startStream(it, streamIdleMs) }   // from here, a gap of streamIdleMs ends the stream
            val parser = SseStreamParser(wire = wireFormat)
            // A sealed turn's reply: every event opens in order, before the parser sees it, and the stream is complete only after its
            // authenticated end (SealedChat.open): a plaintext chunk, a missing end or any other SSE field fails the turn. The parser never
            // sees ciphertext. Nothing here ever sends the request again.
            val opener = sealedChat
            fun decryptionFailed() = LlmError(LlmError.Source.Provider(providerName),
                "the encrypted answer couldn't be decrypted, so it isn't shown. try again. if it keeps happening, re-verify from the lock icon.",
                url = endpoint, requestHeaders = headers, requestBodyJson = prettyBody, underlyingError = E2EEError.DecryptionFailed)

            // Elision runs HERE, on the stream, so raw markup never reaches the UI even for a beat.
            // The Messages wire's tool calls are structured blocks, never text, so its markup elision stays off.
            val elision = StreamingMarkupElision(enabled = tools.isNotEmpty() && !messagesWire)
            val raw = StringBuilder()
            val reasoning = StringBuilder()
            var finishReason: String? = null
            var endedWithoutDone = false
            // Raw response text for signature content binding: near.ai signs sha256 over the response lines re-joined
            // with "\n" (streaming) or the whole raw body (non-streaming) — captured exactly as received, blank
            // SSE separator lines included.
            val rawResponseText = StringBuilder()
            val isSSE = answer.contentType.contains("text/event-stream")

            // One text write per network read, not per delta (SealedStreamCadenceTest). Each onPartial is a transcript
            // state write and a recomposition. The plain path used to write a burst's deltas microseconds apart, and the main thread's
            // StateFlow collector conflated them. The sealed path opens each frame before its write, so the same burst reached the
            // main thread once per delta: scrolling stuttered on near.ai only, and worse the further the phone fell behind. The write
            // waits until the socket's buffer holds no further complete line, the moment the next read would wait on the network.
            // So a slow stream still draws every read, a burst draws once, and the decrypt's cost no longer sets the cadence. The
            // text, its order and the stream's end are unchanged. Every exit flushes, so text already opened is never held back.
            var partialPending = false
            fun flushPartial() { if (partialPending) { partialPending = false; onPartial(elision.visibleContent) } }

            val progress = newProgress()
            // Words, and then no end: they stay (each sealed chunk was authenticated before it was shown), as after a stop, and the reply is one cut short:
            // never whole, never verified, and no call of it runs (conformance/vendor/turnends.json).
            var endMissing = false
            var inReasoning = false
            fun handle(event: SseEvent) {
                when (event) {
                    is SseEvent.Content -> {
                        raw.append(event.text)
                        val visible = elision.append(event.text)
                        if (visible.isNotEmpty()) { partialPending = true; inReasoning = false }
                        if (visible.isNotEmpty() && elision.visibleContent.isNotBlank()) progress.onWords() else progress.onWork()   // hidden: a call written as text
                    }
                    is SseEvent.Reasoning -> if (event.text.isNotEmpty()) {
                        if (!inReasoning) { inReasoning = true; flushPartial(); onReasoningStarted() }
                        reasoning.append(event.text); progress.onWork()
                    }
                    is SseEvent.Finish -> {
                        finishReason = event.reason; if (event.reason in FINISHED) progress.onFinish()
                        if (event.reason in OVER && parser.toolCalls.isEmpty() && !elision.markerSeen && elision.visibleContent.isNotBlank()) { flushPartial(); onReplyFinished() }
                    }
                    is SseEvent.ToolCallFragment -> if (!event.name.isNullOrEmpty() || !event.argumentsDelta.isNullOrEmpty()) progress.onWork()   // assembled by the parser
                    SseEvent.Done -> Unit
                }
            }

            val sealedReads = if (isSSE && opener != null) SealedReplyReads(StreamTimeouts.idle(answer.sealed!!.body, streamIdleMs), hangUp = answer.sealed::close) else null
            val watch = if (isSSE) launch { progress.watch(answer.hangUp) } else null
            if (isSSE) try {
                if (opener != null) {
                    // The body as it arrives, a network read at a time: what one read brought is opened and drawn before the next is waited for.
                    // The reply is whole at its sealed end, and the turn over (2026-12-27). Whether that end is authentic stays the opener's to say: it is
                    // given the [DONE] it asks for after a record that says it is the end, and refuses the reply when it wasn't.
                    val reads = sealedReads!!
                    try {
                        opener.open(flow {
                            val saysWhole = reads.untilEnd(::flushPartial) { piece, says ->
                                // nothing but a missing end can be wrong with [DONE]
                                if (says == SealedReplyReads.Record.DONE) endMissing = true
                                emit(piece)
                            }
                            // closed first: every record that came has opened, and what the opener still finds wrong is the missing end
                            if (saysWhole) emit(DONE_BYTES) else endMissing = true
                        }).collect { record -> for (event in parser.consume(String(record, Charsets.UTF_8))) handle(event) }
                        endMissing = false   // the opener ends without an error only for the whole reply
                        reads.finishQuietly(setupStands)
                    } catch (e: E2EEError) {
                        // the enclave saying that it stopped is authenticated like any record
                        if (!endMissing && e !== E2EEError.Aborted || elision.visibleContent.isBlank()) throw decryptionFailed()
                        endMissing = true
                    } catch (e: java.io.IOException) {
                        if (!isActive || elision.visibleContent.isBlank()) throw if (progress.overdue) java.net.SocketTimeoutException("timeout") else e
                        endMissing = true
                    }
                } else answer.source!!.let { source ->
                // Lines, not fixed byte blocks: decoding an arbitrary slice as UTF-8 splits multi-byte codepoints.
                try { while (true) {
                    // The next line is not here yet: this read is done, so draw what it brought before waiting on the network.
                    if (source.buffer.indexOf('\n'.code.toByte()) < 0L) flushPartial()
                    val line = source.readUtf8Line() ?: break
                    rawResponseText.append(line).append('\n')
                    for (event in parser.consume(line + "\n")) handle(event)
                    // Stop after the [DONE] *event*, not the [DONE] line: the trailing blank line is in the signed
                    // payload. A keep-alive server never closes; once the terminator is in the text we can leave.
                    if (parser.sawDone && rawResponseText.endsWith("\n\n")) break
                    if (parser.streamFailed) break   // a Messages error event: nothing after it is read
                } } catch (e: java.io.IOException) {
                    // Silent past its limit, or cut by the network, with part of the answer shown: a reply cut short, as one whose stream just ends
                    // is, and its text stays (2026-12-27; the turn failed and the text went). A stop is a stop. What the model finished is whole
                    // without [DONE], its call too (the Messages wire's end is message_stop).
                    if (!isActive) throw e
                    if (finishReason !in FINISHED || messagesWire) {
                        if (elision.visibleContent.isBlank()) throw if (progress.overdue) java.net.SocketTimeoutException("timeout") else e
                        endMissing = true
                    }
                } }
                // Stream closed right after `data: [DONE]\n` with no terminator. The signed form still includes the event's blank line.
                if (parser.sawDone && !rawResponseText.endsWith("\n\n")) rawResponseText.append('\n')
                // Stream ended without [DONE]: flush whatever the parser still buffers. A final record with no trailing blank line is
                // opened (above) and read like any other (teemoon-ios docs/E2EE_V3.md (iOS, not in its public tree), "Stream end"): its content, reasoning and finish reach the turn.
                endedWithoutDone = !parser.sawDone
                if (!parser.sawDone && !parser.streamFailed) for (event in parser.consume("\n\n")) handle(event)
            } finally {
                // The end, a stop, or a failure. Text opened before a later frame failed was already authenticated frame by
                // frame, and the per-delta writes showed it before this change. The flush keeps that: a failed open throws
                // after this and still fails the turn.
                watch?.cancel()
                sealedReads?.close()
                flushPartial()
            } else {
                // Non-streaming JSON (E2EE servers force stream=false; also any provider that ignores the stream flag).
                val body = answer.text()
                rawResponseText.append(body)
                val opened = if (opener == null) body else try { String(opener.openJson(body.toByteArray(Charsets.UTF_8)), Charsets.UTF_8) }
                    catch (_: E2EEError) { throw decryptionFailed() }
                val out = consumeNonStreamingResponse(opened, parser, headers, prettyBody)
                out.content?.let { raw.append(it); elision.append(it) }
                out.reasoning?.let { reasoning.append(it) }
                finishReason = out.finishReason
                if (raw.isNotEmpty() && parser.toolCalls.isEmpty()) onPartial(elision.visibleContent)
            }
            // A Messages `error` event after a 200: worded like the same error as an HTTP status (overloaded_error → 529). Text that
            // streamed before it was shown; the turn fails as any failed turn after an answer started.
            parser.anthropic?.error?.let { throw streamError(it, headers, prettyBody, rawResponseText.toString()) }
            elision.finish().takeIf { it.isNotEmpty() }?.let { onPartial(elision.visibleContent) }
            lastRawTranscript = sealedReads?.textSoFar() ?: rawResponseText.toString()

            if (endMissing) finishReason = null
            // Structured calls are the primary path; text recovery is the fallback for models that answer with markup regardless.
            val structured = parser.toolCalls.filterValues { it.name.isNotEmpty() && !endMissing }
            val textCalls = if (structured.isEmpty() && !messagesWire && !endMissing) ToolCallFormat.parseAny(raw.toString(), tools.map(GenerationEngine::recoverySpec)) else emptyMap()

            // 5. The signature covers this round's request/response pair. Under E2EE the signer may hash either
            // the wire (encrypted) or plaintext request body — offer both candidates.
            // A sealed reply's signature is stored once the server has said [DONE], and covers it: it is asked for then, and not at all without it.
            val bodies = if (isE2EEActive) listOf(bodyToSend, plaintextBody) else listOf(bodyToSend); val raws = lastRawTranscript
            val ctx = teeContext
            val chatID = parser.chatCompletionId
            lastChatCompletionId = chatID
            val verify: (suspend () -> ResponseVerification?)? = if (ctx == null || chatID == null || endMissing) null else {
                { var claimed: SignatureHold.Signer? = null
                  (if (sealedReads == null) raws else sealedReads.signedText())?.let { raw -> SealedReplyReads.whileStands(setupStands) { TEESignatureVerifier.verify(chatID, ctx.attestation, exchange = SignedExchange(bodies, raw, sealedChat?.receipt),
                    fetchSignature = { id, algo -> fetchSignature(ctx, id, algo) }, sleepMs = sleepMs, context = ctx, setupStands = setupStands, claimed = { claimed = it }) } }?.let { SealedReplyReads.heard(it, sealedReads?.saidMore == true) }
                    // for the place the reply came from, whatever is open by now
                    ?.also { verdict -> heldModel?.let { signatureHolds.note(verdict, it, wrongsBefore, claimed) } } }
            }

            return TurnResult(
                content = elision.visibleContent,
                reasoning = reasoning.toString(),
                toolCalls = structured.ifEmpty { textCalls },
                isTextBasedToolCall = structured.isEmpty() && textCalls.isNotEmpty(),
                wasTruncated = finishReason == "length",
                finishReason = finishReason, endedWithoutDone = endedWithoutDone,
                completionTokens = parser.completionTokens,
                // The Messages wire's response content (thinking with its signature, redacted_thinking, tool_use): the engine puts it on
                // the assistant message so the next request of this turn echoes it unchanged. null on every other wire.
                assistantBlocks = parser.anthropic?.assistantContent,
                report = TurnReport(url = endpoint, requestHeaders = headers, requestBodyJson = prettyBody, sealedBodyJson = sealedBody,
                    isE2eeActive = isE2EEActive, verify = verify,
                    firstTokenAt = parser.firstDeltaAt, firstVisibleTokenAt = parser.firstVisibleAt, responseAt = responseAt,
                    promptTokens = parser.promptTokens, cachedPromptTokens = parser.cachedPromptTokens,
                    // Input-token accounting. Skipped under E2EE, where the sent-size estimate would be measuring ciphertext.
                    promptBudget = if (isE2EEActive) null else parser.promptTokens?.let { PromptBudget(PromptBudget.estimateSentTokens(messages), it) },
                    providerName = providerName),
            )
        }

        val wire = nearWire
        if (wire != null) {
            val reply = try {
                wire.post(endpoint, headers, bodyToSend, gatewayPin, StreamTimeouts.HEADER_WAIT_MS.milliseconds) { teeContext?.refusalBeforeTheFirstByte(earlier)?.let { throw it } }
            } catch (e: GatewayPinRefused) {
                // nothing was sent, and the record is asked for again before the next send
                throw LlmError(LlmError.Source.Provider(providerName), GatewayPinRefused.USER_MESSAGE, url = endpoint, underlyingError = e)
            } catch (e: SealRevoked) { throw LlmError(LlmError.Source.Provider(providerName), e.reason, url = endpoint, underlyingError = e) }
            return@withContext try { read(Answer(reply.status, reply::header, null, reply, reply::close)) } catch (e: Throwable) { reply.close(); throw e }
        }
        val call = callClient.newCall(request)
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val watcher = launch { try { awaitCancellation() } finally { if (!finished.get()) call.cancel() } }
        try { call.execute().use { response -> read(Answer(response.code, { response.header(it) }, response.body.source(), null, call::cancel)) } }
        catch (e: java.io.IOException) {
            if (call.isCanceled() && !isActive) throw kotlinx.coroutines.CancellationException("stopped").apply { initCause(e) }
            throw e
        } finally { finished.set(true); watcher.cancel() }
    }

    /** The effort field was refused; caught one level up, never surfaced. */
    private class EffortRefused : Exception()
    private class StaleKey(val answer: LlmError) : Exception()

    class KeysSpent : Exception()

    /**
     * `GET <gateway>/signature/{id}?model=&signing_algo=` — the gateway stores the GPU node's signature; direct nodes do
     * not reliably sign. The algo is always explicit, the server default may change (the SDK calls ECDSA "legacy"); which
     * one is asked first is TEESignatureVerifier's call (iOS).
     */
    internal suspend fun fetchSignature(ctx: TeeContext, chatID: String, algo: String): Pair<Int, ByteArray> = withContext(Dispatchers.IO) {
        val url = (ctx.baseUrl.trimEnd('/') + "/signature/$chatID").toHttpUrl().newBuilder()
            .addQueryParameter("model", ctx.model).addQueryParameter("signing_algo", algo).build()
        val headers = if (ctx.apiKey.isEmpty()) emptyMap() else mapOf("Authorization" to "Bearer ${CredentialHeaders.checked(ctx.apiKey)}")
        // the key goes to the gateway: on the pinned connection, like the chat request (1.2.0)
        (nearWire ?: sharedNearWire).get(url.toString(), headers, ctx.pinnedFingerprint)
    }

    // MARK: - Request construction

    private fun makeBody(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>): ByteArray {
        val body = LinkedHashMap<String, JsonElement>()
        body["model"] = JsonPrimitive(model)
        body["messages"] = JsonArray(withoutPrivateKeys(messages).map { it.toJson() })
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

    /**
     * The Messages body (teemoon-ios docs/ANTHROPIC_MESSAGES.md §3): extra parameters and effort never merge; a history the mapper cannot
     * say (a remote image) throws here, and a body or header outside the allowlist throws in [runTurn] once the request exists, both before
     * the wire. Same sorted-keys bytes rule as [makeBody], in Foundation's exact form ([AnthropicMessagesRequest.bytes]).
     */
    private fun anthropicBody(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>): JsonObject = try {
        AnthropicMessagesRequest.body(messages, wireTools(tools).map { (it as JsonObject)["function"] }, includeTools, model,
            maxTokens ?: AnthropicMessagesRequest.DEFAULT_MAX_TOKENS, anthropicThinking)
    } catch (e: AnthropicMessagesRequest.MappingException) { throw refusedBeforeTheWire(e) }

    /** The body or its headers broke the allowlist, or the history cannot be said on this wire: nothing was sent. */
    private fun refusedBeforeTheWire(cause: Exception) = LlmError(LlmError.Source.Provider(providerName),
        "teemoon stopped this request before sending it: it asked for something this place isn't allowed to receive.",
        url = endpoint, underlyingError = cause)

    /** A Messages `error` event after a 200, read through the same error line as an HTTP error body. */
    private fun streamError(failure: AnthropicStreamDecoder.StreamError, headers: Map<String, String>, body: String, response: String): LlmError {
        val status = failure.status ?: 500
        val envelope = JsonObject(mapOf("type" to JsonPrimitive("error"), "error" to JsonObject(mapOf(
            "type" to JsonPrimitive(failure.type ?: ""), "message" to JsonPrimitive(failure.message ?: "")))))
        return LlmError(LlmError.Source.Provider(providerName), LlmError.apiErrorMessage(envelope.toString(), status, providerName), httpStatus = status,
            url = endpoint, requestHeaders = headers, requestBodyJson = body, responseBody = response)
    }

    /** The reasoning fields this request carries: the title request's lowest level ignores developer mode's pick (iOS effortFields). */
    private fun effortFields(): Map<String, JsonElement>? =
        if (lowestEffort) effort?.let { it.effort.bodyFields(it.provider, chosen = null) } else effort?.bodyFields()

    /**
     * SORTED KEYS, at every depth (iOS, `.sortedKeys`; the conformance rule): a chat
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
     * Seals the whole chat body as v4 under [modelId], the attested id (v4 refuses aliases: cloud-api `model_alias_rejected`). Fails closed: a
     * request that goes anywhere but chat completions, a body with a key outside the allow-list (B14) or one that would ask for a reply field
     * in the clear, and a seal that throws all become a thrown [LlmError], so a caller can never fall back to sending the plaintext body
     * under an E2EE promise. Internal so the regression tests can drive each.
     */
    internal fun sealedChat(plaintextBody: ByteArray, peer: E2EEPeer, modelId: String, headers: Map<String, String> = emptyMap()): SealedChat {
        val path = runCatching { endpoint.toHttpUrl().encodedPath }.getOrNull()
        val parsed = runCatching { json.parseToJsonElement(String(plaintextBody, Charsets.UTF_8)) }.getOrNull()
        if (path != SEALED_PATH || parsed == null || !isSealable(parsed)) throw encryptionFailedError(headers, plaintextBody, E2EEError.EncryptionFailed)
        val inner = sortedKeys(JsonObject((parsed as JsonObject) + ("model" to JsonPrimitive(modelId))))
        return try { peer.seal(endpoint, inner.toString().toByteArray(Charsets.UTF_8)) } catch (_: E2EEError) {
            throw encryptionFailedError(headers, plaintextBody, E2EEError.EncryptionFailed)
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
