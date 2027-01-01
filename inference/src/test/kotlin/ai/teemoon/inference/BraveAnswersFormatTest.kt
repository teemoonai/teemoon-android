// ports: teemoonTests/ProviderCatalogAdapterTests.swift (iOS v1.3.2; the BraveAnswersFormatTests suite only)
package ai.teemoon.inference

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Brave interleaves `<citation>{…}</citation>` and a trailing `<usage>{…}</usage>`
 * into the assistant's `content`, so teemoon rendered raw JSON (and base64
 * favicon URLs) inside the prose.
 *
 * NOT PORTED: `realAnswerSplitsIntoProseAndSources`. It reads the captured live
 * answer `teemoonTests/Fixtures/brave_answers_content.txt`, which crosses only
 * through `conformance/` (§7.2) and has no kit class yet.
 */
class BraveAnswersFormatTest {

    /**
     * `split` runs on every streaming delta, so a block that hasn't closed yet
     * must be withheld — otherwise the user watches `{"start_index": 58, "e`
     * type across the screen before it vanishes.
     */
    @Test fun partialBlocksAreWithheldWhileStreaming() {
        assertEquals("Paris is the capital.", BraveAnswersFormat.split("Paris is the capital.<cit").visible)
        assertEquals("Paris is the capital.", BraveAnswersFormat.split("Paris is the capital.<").visible)
        assertEquals("Paris.", BraveAnswersFormat.split("""Paris.<citation>{"start_index": 5, "url": "https://ex""").visible)
        assertEquals("Paris.", BraveAnswersFormat.split("Paris.<usage>{\"X-Request").visible)
        // A "<" that can't begin a block is ordinary text and must survive.
        assertEquals("2 < 3 is true", BraveAnswersFormat.split("2 < 3 is true").visible)
        assertEquals("use <b>bold</b>", BraveAnswersFormat.split("use <b>bold</b>").visible)
    }

    @Test fun textBetweenBlocksIsJoinedAndUsageIsNotASource() {
        val raw = """One.<citation>{"start_index": 4, "url": "https://a.example/x", "snippet": "s"}</citation> Two.""" +
            """<usage>{"X-Request-Total-Cost": 0.05}</usage>"""
        val (visible, sources) = BraveAnswersFormat.split(raw)
        assertEquals("One. Two.", visible)
        assertEquals(listOf("https://a.example/x"), sources.map { it.url })
        assertEquals("a.example", sources.first().domain)
    }

    /**
     * Every other provider streams plain content — the split must be a no-op
     * for text with no blocks (it runs per delta on the shared path).
     */
    @Test fun plainAnswersPassThroughUnchanged() {
        val plain = "Here is a normal answer with a [link](https://example.com) and math: 2<3."
        val (visible, sources) = BraveAnswersFormat.split(plain)
        assertEquals(plain, visible)
        assertTrue(sources.isEmpty())
    }

    /** Android-only: the properties the live-fixture test pins, on a literal. */
    @Test fun citationsAreDedupedByUrlTitlelessAndStripOfWww() {
        val raw = "**Paris** is the capital" +
            """<citation>{"start_index": 5, "end_index": 5, "number": 1, "url": "https://www.en.wikipedia.org/wiki/Paris", "favicon": "https://imgs.search.brave.com/x", "snippet": "Paris is the capital…"}</citation>""" +
            """<citation>{"start_index": 5, "number": 2, "url": "https://www.en.wikipedia.org/wiki/Paris", "snippet": "dup"}</citation>""" +
            """<citation>{"start_index": 5, "number": 3, "snippet": "no url"}</citation>""" +
            """<citation>{"start_index": 5, "number": 4, "url": "", "snippet": "empty url"}</citation>""" +
            " of France.<usage>{\"X-Request-Total-Cost\": 0.0548}</usage>"
        val (visible, sources) = BraveAnswersFormat.split(raw)
        assertEquals("**Paris** is the capital of France.", visible)
        assertEquals(1, sources.size)
        val wiki = sources.first()
        assertEquals("https://www.en.wikipedia.org/wiki/Paris", wiki.url)
        assertEquals("en.wikipedia.org", wiki.domain)
        assertEquals("", wiki.title)              // Brave sends none; the row shows the domain
        assertEquals("Paris is the capital…", wiki.snippet)
    }

    private val kit by lazy { Json.parseToJsonElement(BraveAnswersFormatTest::class.java.getResourceAsStream("/bravesplit.json")!!.readBytes().decodeToString()).jsonObject }
    private fun cases(k: String) = kit[k]!!.jsonArray.map { it.jsonObject }.also { assertTrue(it.isNotEmpty()) }
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    /** protects: a block goes and nothing else does: not the prose after one that was cut off, not a tag that is the answer's own word. */
    @Test fun aFinishedReplyLosesItsBlocksAndNothingElse() {
        val wrong = cases("cases").mapNotNull { c -> val got = BraveAnswersFormat.split(c.s("text"), ended = true)
            if (got.visible == c.s("split") && got.sources.map { it.url } == c["sources"]!!.jsonArray.map { it.jsonPrimitive.content }) null else "${c.s("name")}: $got" }
        assertEquals(emptyList<String>(), wrong)
    }

    /** Cut at every place: what shows is a beginning of the finished text, only ever grows, and has caught up a few letters after it is known. */
    @Test fun aStreamCutAnywhereShowsOnlyABeginningOfTheFinishedText() {
        for (c in cases("cases")) { val text = c.s("text"); val whole = c.s("split"); var before = ""
            for (n in 0..text.length) { val now = BraveAnswersFormat.split(text.take(n)).visible
                assertTrue("${c.s("name")} at $n: $now", whole.startsWith(now)); assertTrue("${c.s("name")} at $n took back text", now.startsWith(before)); before = now } }
        for (words in listOf("a <citation> b", "a <usage>{\"t", "a <cite", "a <usage>\n", "a <usage> {")) assertEquals(words, BraveAnswersFormat.split(words).visible)
        for (held in listOf("<", "<usage", "<usage>")) assertEquals(BraveAnswersFormat.Split("a", emptyList(), held), BraveAnswersFormat.split("a$held"))
        for (cut in listOf("<usage>{", "<usage>{\"X-Req", "<usage>{\"X-Request-A\": 1}</us")) assertEquals(BraveAnswersFormat.Split("a", emptyList(), ""), BraveAnswersFormat.split("a$cut"))
    }

    /** protects: a block cut off at the end of the reply is dropped wherever it was cut; the words before it, and a tag with no body, are not. */
    @Test fun aBlockCutOffAtTheEndIsDropped() {
        for ((tag, block) in listOf("<citation>" to """<citation>{"start_index": 5, "url": "https://a.example/x", "snippet": "a \"q\" } <usage> </citation> é"}</citation>""", "<usage>" to """<usage>{"X-Request-Requests": 1, "X-Request-Total-Cost": 5.48e-2}</usage>"""))
            for (n in 0 until block.length) assertEquals(if (n > tag.length) "Paris." else "Paris." + block.take(n), BraveAnswersFormat.split("Paris." + block.take(n), ended = true).visible)
    }

    /** protects: a reply saved with the blocks in it is read without them, and nothing else is taken from anyone's words, code least of all. */
    @Test fun aSavedReplyIsReadWithoutTheBlocks() {
        val wrong = (cases("cases") + cases("savedOnly")).mapNotNull { c -> val got = BraveAnswersFormat.cleanSaved(c.s("text")); if (got == c.s("saved")) null else "${c.s("name")}: $got" }
        assertEquals(emptyList<String>(), wrong)
    }
}
