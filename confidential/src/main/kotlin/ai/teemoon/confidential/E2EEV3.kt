// ports: teemoon/Confidential/E2EEV3.swift (iOS v1.2.0; iOS feat/e2ee-v3; spec teemoon-ios docs/E2EE_V3.md and kit conformance/e2ee-v3.json 1.0.0 at 1d049468)
//
// near.ai E2EE v3 (teemoon-ios docs/E2EE_V3.md (iOS, not yet public)): the request AAD and field labels, and the strict reply opener.
// Written from near.ai's protocol doc (inference-proxy docs/e2ee.md); nothing here is copied from its SDK.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** `(field's JSON pointer) -> (ephemeral X25519 secret, XChaCha nonce)`. TEST SEAM for the kit's fixed keys; nil answers draw fresh ones. Production never passes it. */
typealias FieldSeal = (String) -> Pair<ByteArray, ByteArray>?

object E2EEV3 {
    /**
     * The only version a sealed request carries. No answer from the server sends v2: near.ai defines no trusted "v3 unsupported"
     * signal (teemoon-ios docs/E2EE_V3.md (iOS, not yet public) "Downgrade rule"). Do not add a fallback here or in the transport.
     */
    const val VERSION = "3"
    val DOMAIN: ByteArray = "nearai-e2ee-request-v3".toByteArray()
}

enum class E2EESuite(val id: Int) { ECDSA(1), ED25519(2) }

/** The v3 request field labels. `[]` is literal: every array position shares its label. */
enum class E2EEFieldLabel(val label: String) {
    MESSAGES_CONTENT("messages[].content"),
    MESSAGES_REASONING_CONTENT("messages[].reasoning_content"),
    MESSAGES_REASONING("messages[].reasoning"),
    MESSAGES_NAME("messages[].name"),
    MESSAGES_REFUSAL("messages[].refusal"),
    MESSAGES_AUDIO_DATA("messages[].audio.data"),
    TOOL_CALL_NAME("messages[].tool_calls[].function.name"),
    TOOL_CALL_ARGUMENTS("messages[].tool_calls[].function.arguments"),
    MESSAGE_FUNCTION_CALL_NAME("messages[].function_call.name"),
    MESSAGE_FUNCTION_CALL_ARGUMENTS("messages[].function_call.arguments"),
    TOOL_NAME("tools[].function.name"),
    TOOL_DESCRIPTION("tools[].function.description"),
    TOOL_PARAMETERS("tools[].function.parameters"),
    TOOL_CHOICE_NAME("tool_choice.function.name"),
    FUNCTION_CALL_NAME("function_call.name"),
}

/** `"nearai-e2ee-request-v3" ‖ suite ‖ reply public key`. Never empty, so a v3 field can't be sealed without it. */
class E2EERequestAAD(suite: E2EESuite, replyPublicKey: ByteArray) {
    val prefix: ByteArray

    init {
        var key = replyPublicKey.copyOf()
        when (suite) {
            E2EESuite.ED25519 -> if (key.size != 32) throw E2EEError.InvalidKeyLength
            E2EESuite.ECDSA -> {
                if (key.size == 64) key = byteArrayOf(0x04) + key
                if (key.size != 65 || key[0] != 0x04.toByte()) throw E2EEError.InvalidKeyLength
            }
        }
        prefix = E2EEV3.DOMAIN + byteArrayOf(suite.id.toByte()) + key
    }

    fun field(label: E2EEFieldLabel): ByteArray = prefix + byteArrayOf(0) + label.label.toByteArray(Charsets.UTF_8)
}

/**
 * Opens a v3 reply (JSON or one SSE line) strictly: every protected container must have its type and every protected value must open, or
 * the whole reply is refused. Replies use empty AAD. Never pass ciphertext through on failure: every refusal is an [E2EEError].
 */
class E2EEReplyOpener(private val peer: E2EEPeer) {
    fun openChat(body: JsonObject, streaming: Boolean): JsonObject {
        val choices = array(body["choices"], "choices") ?: return body
        val out = body.toMutableMap()
        out["choices"] = JsonArray(choices.mapIndexed { i, raw ->
            val path = "choices[$i]"
            val choice = (raw as? JsonObject ?: throw E2EEError.MalformedReply(path)).toMutableMap()
            val key = if (streaming) "delta" else "message"
            obj(choice[key], "$path.$key")?.let { choice[key] = openMessage(it, "$path.$key", streaming) }
            obj(choice["logprobs"], "$path.logprobs")?.let { logprobs ->
                val opened = logprobs.toMutableMap()
                for (list in listOf("content", "refusal"))
                    array(logprobs[list], "$path.logprobs.$list")?.let { opened[list] = JsonArray(openLogprobs(it, "$path.logprobs.$list")) }
                choice["logprobs"] = JsonObject(opened)
            }
            JsonObject(choice)
        })
        return JsonObject(out)
    }

    /** One SSE line. Comments, `event:` lines, empty data and `[DONE]` pass; a chunk without `choices` passes. */
    fun openSSELine(line: String): String {
        if (!line.startsWith("data:")) return line
        var data = line.substring(5)
        if (data.startsWith(" ")) data = data.substring(1)
        if (data.isEmpty() || data == "[DONE]") return line
        val chunk = runCatching { Json.parseToJsonElement(data) }.getOrNull() as? JsonObject ?: throw E2EEError.MalformedReply("SSE data")
        if (chunk["choices"] == null || chunk["choices"] is JsonNull) return line
        return "data: " + openChat(chunk, streaming = true).toString()
    }

    private fun openMessage(message: JsonObject, path: String, streaming: Boolean): JsonObject {
        var m = message
        when (val content = message["content"]) {
            null, JsonNull -> Unit
            is JsonArray -> m = JsonObject(m + ("content" to JsonArray(content.mapIndexed { i, raw ->
                strings(listOf("text"), raw as? JsonObject ?: throw E2EEError.MalformedReply("$path.content[$i]"), "$path.content[$i]")
            })))
            is JsonPrimitive -> if (content.isString) m = JsonObject(m + ("content" to JsonPrimitive(open(content.content, "$path.content")))) else throw E2EEError.MalformedReply("$path.content")
            else -> throw E2EEError.MalformedReply("$path.content")
        }
        m = strings(listOf("reasoning_content", "reasoning", "refusal"), m, path)
        obj(message["audio"], "$path.audio")?.let { m = JsonObject(m + ("audio" to strings(listOf("data"), it, "$path.audio"))) }
        array(message["tool_calls"], "$path.tool_calls")?.let { calls ->
            m = JsonObject(m + ("tool_calls" to JsonArray(calls.mapIndexed { i, raw ->
                val callPath = "$path.tool_calls[$i]"
                val call = raw as? JsonObject ?: throw E2EEError.MalformedReply(callPath)
                obj(call["function"], "$callPath.function")?.let { fn -> JsonObject(call + ("function" to strings(listOf("name", "arguments"), fn, "$callPath.function"))) } ?: call
            })))
        }
        obj(message["function_call"], "$path.function_call")?.let { m = JsonObject(m + ("function_call" to strings(listOf("name", "arguments"), it, "$path.function_call"))) }
        if (streaming) obj(message["nearai_tool_result"], "$path.nearai_tool_result")?.let {
            m = JsonObject(m + ("nearai_tool_result" to strings(listOf("output"), it, "$path.nearai_tool_result")))
        }
        return m
    }

    private fun openLogprobs(entries: List<JsonElement>, path: String): List<JsonElement> = entries.mapIndexed { i, raw ->
        val entryPath = "$path[$i]"
        var entry = strings(listOf("token"), raw as? JsonObject ?: throw E2EEError.MalformedReply(entryPath), entryPath)
        when (val bytes = entry["bytes"]) {
            null, JsonNull -> Unit
            is JsonPrimitive -> {
                if (!bytes.isString) throw E2EEError.MalformedReply("$entryPath.bytes")
                val value = runCatching { Json.parseToJsonElement(open(bytes.content, "$entryPath.bytes")) }.getOrNull() ?: throw E2EEError.MalformedReply("$entryPath.bytes")
                entry = JsonObject(entry + ("bytes" to value))
            }
            else -> throw E2EEError.MalformedReply("$entryPath.bytes")
        }
        array(entry["top_logprobs"], "$entryPath.top_logprobs")?.let { entry = JsonObject(entry + ("top_logprobs" to JsonArray(openLogprobs(it, "$entryPath.top_logprobs")))) }
        entry
    }

    private fun strings(keys: List<String>, o: JsonObject, path: String): JsonObject {
        val out = o.toMutableMap()
        for (key in keys) when (val v = o[key]) {
            null, JsonNull -> continue
            is JsonPrimitive -> if (v.isString) out[key] = JsonPrimitive(open(v.content, "$path.$key")) else throw E2EEError.MalformedReply("$path.$key")
            else -> throw E2EEError.MalformedReply("$path.$key")
        }
        return JsonObject(out)
    }

    /** `""` is the protocol's encrypted empty field. */
    private fun open(hex: String, @Suppress("UNUSED_PARAMETER") path: String): String {
        if (hex.isEmpty()) return ""
        return try { peer.decrypt(hex) } catch (_: Exception) { throw E2EEError.DecryptionFailed }
    }

    private fun obj(v: JsonElement?, path: String): JsonObject? = when (v) {
        null, JsonNull -> null
        is JsonObject -> v
        else -> throw E2EEError.MalformedReply(path)
    }

    private fun array(v: JsonElement?, path: String): JsonArray? = when (v) {
        null, JsonNull -> null
        is JsonArray -> v
        else -> throw E2EEError.MalformedReply(path)
    }
}

/** The version a sealed request carried, read from the header that went out, and the expert view's line for it (teemoon-ios docs/E2EE_V3.md (iOS, not yet public) "The expert view"). */
object E2EEVersionCopy {
    /**
     * Final wording (the maintainer in pm, 2026-11-29, private notes; iOS): 1.1.1's label · value style. A change is a new go.
     * It rides as a second line of the expert chain's encryption target, after a sealed send only.
     */
    fun expertLine(version: String?): String? = version?.let { "encryption · near.ai E2EE v$it" }

    fun version(sentWith: Map<String, String>?): String? = sentWith?.entries?.firstOrNull { it.key.equals("X-Encryption-Version", ignoreCase = true) }?.value
}
