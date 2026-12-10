// ports: teemoonTests/ConformanceRowTitleVectors.swift (iOS v1.2.0)
//
// conformance/vendor/rowtitle.json (kit 0.1.0, byte for byte iOS's): every case runs through ThreadListTitle.text.
// Never blank: since 1.1.0 an image-first chat (first message content "") showed a blank row on iOS.
package ai.teemoon.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RowTitleKitTest {
    private class Case(val name: String, val stored: String?, val turns: List<ThreadListTitle.Turn>, val expected: String)

    private val doc = Json.parseToJsonElement(javaClass.getResourceAsStream("/rowtitle.json")!!.reader().readText()).jsonObject
    private val cases = doc["vectors"]!!.jsonObject["cases"]!!.jsonArray.map { c ->
        val o = c.jsonObject
        Case(o["name"]!!.jsonPrimitive.content, o["storedTitle"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content,
            o["messages"]!!.jsonArray.map { ThreadListTitle.Turn(it.jsonObject["role"]!!.jsonPrimitive.content, it.jsonObject["content"]!!.jsonPrimitive.content) },
            o["expected"]!!.jsonPrimitive.content)
    }

    @Test fun theKitIsRowtitle010With11Cases() {
        assertEquals("rowtitle", doc["fixtureClass"]!!.jsonPrimitive.content)
        assertEquals("0.1.0", doc["kitVersion"]!!.jsonPrimitive.content)
        assertEquals(11, cases.size)
    }

    @Test fun everyCaseTitlesAsTheRuleSays() {
        val red = cases.withIndex().filter { (_, c) -> ThreadListTitle.text(c.stored, c.turns) != c.expected }
        assertTrue("red cases: " + red.joinToString { (i, c) -> "$i ${c.name} -> '${ThreadListTitle.text(c.stored, c.turns)}' want '${c.expected}'" }, red.isEmpty())
    }

    @Test fun noCaseIsBlank() { for (c in cases) assertTrue(c.name, c.expected.isNotBlank()) }

    // Android only (the maintainer 2026-11-24): until this fix a send of images alone stored "image" / "N images" as the stored title,
    // first write wins. Those rows already in a store count as NO title, so the first user text shows; no migration.
    private fun u(s: String) = ThreadListTitle.Turn("user", s)
    private fun a(s: String) = ThreadListTitle.Turn("assistant", s)

    @Test fun anAutoImageTitleStoredBeforeThisFixGivesWayToTheFirstUserText() {
        assertEquals("what colour is the bell?", ThreadListTitle.text("3 images", listOf(u(""), a("Bicycles."), u("what colour is the bell?"))))
        assertEquals("what colour is the bell?", ThreadListTitle.text("image", listOf(u(""), a("A bicycle."), u("what colour is the bell?"))))
    }

    @Test fun aStoredImageTitleWithNoTextStillReadsImage() {
        assertEquals("image", ThreadListTitle.text("image", listOf(u(""), a("A bicycle."))))
        assertEquals("image", ThreadListTitle.text("3 images", listOf(u(""), a("Bicycles."))))
    }

    @Test fun onlyTheExactAutoTitlesAreSet_AsideAnImportedChatsOwnTitleWins() {
        assertEquals("images of Lisbon", ThreadListTitle.text("images of Lisbon", listOf(u("hi"))))
        assertEquals("2 images please", ThreadListTitle.text("2 images please", listOf(u("hi"))))
    }
}
