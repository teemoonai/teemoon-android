// Ported from nearai/inference-sdk examples/example-js/tests/chat-output.test.ts (MIT, Copyright (c) 2026 NEAR AI).
package ai.teemoon.nearai.examples.utils

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatOutputTest {
    @Test fun rejectsErrorEventsAndInvalidOrConflictingCompletionIds() {
        for (event in listOf("""{"error":"failed"}""", """{"type":"error","message":"failed"}""")) {
            val error = assertFailsWith<IllegalStateException>(event) { read("data: $event\n\ndata: [DONE]\n\n") }
            assertEquals("Stream returned an error", error.message)
        }
        for (id in listOf("\"chat-other\"", "\"\"", "17")) {
            val error = assertFailsWith<IllegalStateException>(id) { read("data: {\"id\":\"chat-first\"}\n\ndata: {\"id\":$id}\n\n") }
            assertContains(error.message.orEmpty(), "completion ID")
        }
    }

    @Test fun validatesTheFinalEventAtEofAndIgnoresBytesAfterDone() {
        val wire = """data: {"id":"chat-1"}"""
        assertEquals("chat-1", read(wire).id)
        val invalid = """data: {"id":"chat-1","extra":"""".toByteArray() + 0xFF.toByte() + "\"}".toByteArray()
        assertFailsWith<CharacterCodingException> { read(invalid) }
        val tail = "$wire\n\ndata: [DONE]\n\ndata: ".toByteArray() + 0xFF.toByte()
        assertEquals("chat-1", read(tail).id)
    }

    @Test fun decodesTextBeforeDoneAcrossByteBoundaries() {
        for (separator in listOf("\n", "\r\n", "\r")) {
            val record = listOf(
                """data: {"id":"chat-fixture",""",
                """data: "choices":[{"delta":{"content":"Hello 🌍"}}]}""",
                "",
                ":",
            ).joinToString(separator).toByteArray()
            for (split in 0..record.size) {
                val output = ChatStreamOutput()
                assertEquals("Hello 🌍", output.pushSplit(record, split))
                assertFalse(output.isDone)
                output.push("$separator${separator}data: [DONE]$separator$separator".toByteArray())
                output.finish()
                assertTrue(output.isDone)
                assertEquals("chat-fixture", output.id)
            }
        }
    }

    @Test fun removesOnlyTheInitialBomAcrossByteBoundaries() {
        val event = """data: {"id":"chat-fixture","choices":[{"delta":{"content":"Hello 🌍"}}]}""" + "\n\n"
        for (prefix in listOf(
            "\uFEFF",
            "\uFEFF\uFEFFdata: {\"error\":\"ignored\"}\n\n",
            ": first\n\n\uFEFFdata: {\"error\":\"ignored\"}\n\n",
        )) {
            val record = (prefix + event).toByteArray()
            for (split in 0..record.size) {
                val output = ChatStreamOutput()
                assertEquals("Hello 🌍", output.pushSplit(record, split))
                assertEquals("chat-fixture", output.id)
            }
        }
    }

    private fun ChatStreamOutput.pushSplit(record: ByteArray, split: Int): String =
        push(record.copyOfRange(0, split)) + push(record.copyOfRange(split, record.size))

    private fun read(wire: String): ChatOutput = read(wire.toByteArray())

    private fun read(wire: ByteArray): ChatOutput = runBlocking { displayChatStream(flowOf(wire)) {} }
}
