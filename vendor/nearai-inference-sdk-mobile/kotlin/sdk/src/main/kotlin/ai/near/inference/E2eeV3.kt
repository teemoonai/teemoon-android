// Ported from nearai/inference-sdk go/e2ee.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Entropy
import ai.near.inference.json.GoJson
import ai.near.inference.json.JsonValue

internal object E2eeV3 {
    private val REQUEST_DOMAIN = "nearai-e2ee-request-v3".toByteArray(Charsets.US_ASCII)

    fun requestAad(algo: SigningAlgorithm, replyPublic: String): ByteArray {
        val (suite, public) = E2eeCipher.canonicalReplyKey(algo, replyPublic)
        return Bytes.concat(REQUEST_DOMAIN, byteArrayOf(suite), public)
    }

    fun fieldAad(aad: ByteArray?, field: String): ByteArray? {
        if (aad == null || aad.isEmpty()) return null
        return Bytes.concat(aad, byteArrayOf(0), field.toByteArray(Charsets.UTF_8))
    }

    private fun objects(value: JsonValue?): List<JsonValue.Obj> =
        value?.arrayOrNull?.items?.filterIsInstance<JsonValue.Obj>() ?: emptyList()

    private fun obj(value: JsonValue?): JsonValue.Obj? = value?.objectOrNull

    private fun transformFields(target: JsonValue.Obj?, fields: List<String>, transform: (String, String) -> String) {
        if (target == null) return
        for (field in fields) {
            val value = target.nonNull(field) ?: continue
            val text = value.stringOrNull ?: throw decryptionFailed()
            target[field] = JsonValue.Str(transform(field, text))
        }
    }

    @JvmSynthetic
    fun encryptChat(body: JsonValue.Obj, key: E2eeModelKey, aad: ByteArray, entropy: Entropy) {
        fun encryptFields(target: JsonValue.Obj?, path: String, vararg fields: String) =
            transformFields(target, fields.asList()) { field, text ->
                E2eeCipher.encryptText(text, key, fieldAad(aad, "$path.$field"), entropy)
            }
        for (m in objects(body["messages"])) {
            m["content"]?.arrayOrNull?.let { m["content"] = JsonValue.Str(String(GoJson.encode(it), Charsets.UTF_8)) }
            encryptFields(m, "messages[]", "content", "reasoning_content", "reasoning", "name", "refusal")
            encryptFields(obj(m["audio"]), "messages[].audio", "data")
            for (call in objects(m["tool_calls"])) {
                encryptFields(obj(call["function"]), "messages[].tool_calls[].function", "name", "arguments")
            }
            encryptFields(obj(m["function_call"]), "messages[].function_call", "name", "arguments")
        }
        for (tool in objects(body["tools"])) {
            val fn = obj(tool["function"])
            encryptFields(fn, "tools[].function", "name", "description")
            val parameters = fn?.get("parameters")
            if (fn != null && parameters != null) {
                val encoded = String(GoJson.encode(parameters), Charsets.UTF_8)
                fn["parameters"] = JsonValue.Str(E2eeCipher.encryptText(encoded, key, fieldAad(aad, "tools[].function.parameters"), entropy))
            }
        }
        encryptFields(obj(obj(body["tool_choice"])?.get("function")), "tool_choice.function", "name")
        encryptFields(obj(body["function_call"]), "function_call", "name")
    }

    private fun responseObject(value: JsonValue?): JsonValue.Obj? {
        if (value == null || value === JsonValue.Null) return null
        return value.objectOrNull ?: throw decryptionFailed()
    }

    private fun responseObjects(value: JsonValue?): List<JsonValue.Obj> {
        if (value == null || value === JsonValue.Null) return emptyList()
        val items = value.arrayOrNull ?: throw decryptionFailed()
        return items.items.map { responseObject(it) ?: throw decryptionFailed() }
    }

    fun decryptChat(body: JsonValue.Obj, key: E2eeKey, stream: Boolean) {
        val decrypt = { _: String, text: String -> E2eeCipher.decryptText(text, key) }
        fun decryptObject(value: JsonValue?, vararg fields: String) = transformFields(responseObject(value), fields.asList(), decrypt)
        val field = if (stream) "delta" else "message"
        for (choice in responseObjects(body["choices"])) {
            val m = responseObject(choice[field])
            transformFields(m, listOf("reasoning_content", "reasoning", "refusal"), decrypt)
            val parts = m?.get("content")?.arrayOrNull
            if (parts != null) {
                for (part in parts.items) {
                    transformFields(part.objectOrNull ?: throw decryptionFailed(), listOf("text"), decrypt)
                }
            } else {
                transformFields(m, listOf("content"), decrypt)
            }
            decryptObject(m?.get("audio"), "data")
            for (call in responseObjects(m?.get("tool_calls"))) {
                decryptObject(call["function"], "name", "arguments")
            }
            decryptObject(m?.get("function_call"), "name", "arguments")
            if (stream) decryptObject(m?.get("nearai_tool_result"), "output")
            val logprobs = responseObject(choice["logprobs"])
            for (name in listOf("content", "refusal")) {
                decryptLogprobs(logprobs?.get(name), key)
            }
        }
    }

    private fun decryptLogprobs(value: JsonValue?, key: E2eeKey) {
        for (entry in responseObjects(value)) {
            transformFields(entry, listOf("token")) { _, text -> E2eeCipher.decryptText(text, key) }
            val bytes = entry.nonNull("bytes")
            if (bytes != null) {
                val text = bytes.stringOrNull ?: throw decryptionFailed()
                val plain = E2eeCipher.decryptText(text, key)
                entry["bytes"] = GoJson.parse(plain.toByteArray(Charsets.UTF_8)) ?: throw decryptionFailed()
            }
            decryptLogprobs(entry["top_logprobs"], key)
        }
    }
}
