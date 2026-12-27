package ai.teemoon.nearai.examples.utils

import ai.teemoon.nearai.JsonNode
import kotlinx.coroutines.flow.Flow
import java.io.ByteArrayOutputStream

/**
 * What the bare examples need of a Chat response: the ID its receipt is filed under, and the text to show.
 * [text] is null for a stream, whose text was printed as it arrived.
 */
class ChatOutput(val id: String, val text: String? = null) {
    companion object {
        fun fromJson(body: ByteArray): ChatOutput {
            val completion = JsonNode.parse(body)
            val id = completion["id"]?.stringValue
            check(!id.isNullOrEmpty()) { "Missing completion ID" }
            return ChatOutput(id, completion["choices"]?.get(0)?.get("message")?.get("content")?.stringValue.orEmpty())
        }
    }
}

/** Prints each text delta of a Chat stream immediately, through the end of the stream. */
suspend fun displayChatStream(body: Flow<ByteArray>, print: (String) -> Unit): ChatOutput {
    val output = ChatStreamOutput()
    body.collect { chunk -> print(output.push(chunk)) }
    print(output.finish() + "\n")
    return ChatOutput(checkNotNull(output.id) { "Missing completion ID" })
}

/** Decodes complete Chat SSE records; keeps partial lines, UTF-8 and CRLF across network chunks. */
class ChatStreamOutput {
    var id: String? = null
        private set
    var isDone = false
        private set

    private val line = ByteArrayOutputStream()
    private var isFirstLine = true
    private var endedInCarriageReturn = false
    private var event = ""
    private val data = mutableListOf<String>()

    /** The text of the records that [chunk] completes. */
    fun push(chunk: ByteArray): String = buildString {
        for (byte in chunk) {
            if (isDone) break
            // The second half of a CRLF, which may start the next chunk.
            val endsCrlf = endedInCarriageReturn && byte == LF
            endedInCarriageReturn = byte == CR
            when {
                endsCrlf -> continue
                byte == CR || byte == LF -> append(endLine())
                else -> line.write(byte.toInt())
            }
        }
    }

    /** The text of a last record that the end of the stream completes. */
    fun finish(): String {
        if (isDone) return ""
        val text = if (line.size() == 0) "" else endLine()
        return text + endRecord()
    }

    private fun endLine(): String {
        // Malformed UTF-8 is an error here, not a replacement character.
        val text = line.toByteArray().decodeToString(throwOnInvalidSequence = true)
            .let { if (isFirstLine) it.removePrefix("\uFEFF") else it }
        line.reset()
        isFirstLine = false
        if (text.isEmpty()) return endRecord()

        val value = text.substringAfter(':', "").removePrefix(" ")
        when (text.substringBefore(':')) {
            "event" -> event = value
            "data" -> data += value
        }
        return ""
    }

    private fun endRecord(): String {
        val payload = data.joinToString("\n")
        val isError = event == "error"
        event = ""
        data.clear()
        check(!isError) { "Stream returned an error" }
        if (payload.isEmpty()) return ""
        if (payload == "[DONE]") {
            isDone = true
            return ""
        }

        val chunk = JsonNode.parse(payload.encodeToByteArray())
        check(chunk["error"] == null && chunk["type"]?.stringValue != "error") { "Stream returned an error" }
        chunk["id"]?.let { next ->
            val nextId = next.stringValue
            check(!nextId.isNullOrEmpty()) { "Invalid completion ID" }
            check(id == null || id == nextId) { "Conflicting completion IDs" }
            id = nextId
        }
        return chunk["choices"]?.get(0)?.get("delta")?.get("content")?.stringValue.orEmpty()
    }

    private companion object {
        const val CR = '\r'.code.toByte()
        const val LF = '\n'.code.toByte()
    }
}
