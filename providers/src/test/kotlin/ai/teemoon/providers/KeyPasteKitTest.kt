// ports: teemoonTests/KeyPasteConformanceTests.swift @ iOS port pending (1.3) (onboarding, the iOS play line)
//
// protects: "all 278 cases run from the vendored fixture" (the maintainer's call, 2026-12-22): which provider a pasted key is named for
// decides where it is sent, and conformance/vendor/keypaste.json, byte for byte iOS's, is the one definition of that. A decoy secret
// (AWS_*, a github token) must never come back: the screen says how many other lines it ignored, and names a github token without
// holding it.
package ai.teemoon.providers

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyPasteKitTest {
    private val bytes by lazy { KeyPasteKitTest::class.java.getResourceAsStream("/keypaste.json")!!.readBytes() }
    private val kit by lazy { Json.parseToJsonElement(bytes.decodeToString()).jsonObject }

    private fun JsonObject.s(k: String) = this[k]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull

    private fun word(h: KeyHint) = when (h) { is KeyHint.Service -> h.service.word; is KeyHint.Server -> h.server.label }

    /** A found row in the fixture's own words. */
    private fun row(f: KeyPaste.Found): Map<String, String?> = buildMap {
        put("key", f.key); put("name", f.name)
        put("verdict", when (val v = f.verdict) {
            is KeyPaste.Found.Verdict.Service -> v.service.word
            KeyPaste.Found.Verdict.AskBrave -> "ask:brave"
            KeyPaste.Found.Verdict.AskSK -> "ask:sk"
            is KeyPaste.Found.Verdict.Mismatch -> "mismatch".also { put("looksLike", v.looksLike.word) }
            KeyPaste.Found.Verdict.Unknown -> "unknown"
            is KeyPaste.Found.Verdict.Server -> "server".also { put("provider", v.server.label) }
            is KeyPaste.Found.Verdict.AskRegion -> "ask:region".also { put("provider", v.server.label) }
            is KeyPaste.Found.Verdict.Pasted -> "pasted".also {
                put("provider", v.to.label); put("base", v.to.base); put("wire", if (v.to.api == Provider.WireFormat.ANTHROPIC_MESSAGES) "anthropic" else "openai") }
            is KeyPaste.Found.Verdict.NotAChatKey -> "never".also { put("provider", v.never.label); put("why", v.never.why.word) }
            is KeyPaste.Found.Verdict.BadAddress -> "bad_address".also {
                when (val p = v.problem) {
                    is PastedAddress.Problem.NotHttps -> { put("why", "not_https"); put("host", p.host) }
                    PastedAddress.Problem.Unreadable -> put("why", "unreadable")
                    PastedAddress.Problem.Several -> put("why", "several")
                }
            }
        })
        f.hint?.let { put("hint", word(it)) }
        f.region?.let { put("region", it.region) }
    }

    @Test fun theKitIsTheSharedFileByteForByte() {
        // Corrected here on 2026-12-23, for the iPhone to take back (conformance/tools/keypaste/generate.py writes these bytes); the stamp alone can't hold a vendored copy.
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("bc5781c294c246aa8d7dddbe968ef13c41266c43bd2eecdd1e462b11d7efa439", sha)
        assertEquals("keypaste", kit.s("fixtureClass"))
        assertEquals("0.5.0", kit.s("kitVersion"))
    }

    @Test fun theTablesAreTheFixtures() {
        assertEquals(kit["minBareLength"]!!.jsonPrimitive.int, KeyPaste.MIN_BARE_LENGTH)
        assertEquals(kit["minNamedLength"]!!.jsonPrimitive.int, KeyPaste.MIN_NAMED_LENGTH)
        val prefixes = kit["prefixes"]!!.jsonArray.map { it.jsonObject }
        assertEquals(prefixes.map { it.s("prefix") }, KeyPrefix.table.map { it.first })
        assertEquals(prefixes.map { it.s("guess") }, KeyPrefix.table.map { it.second.word })
        val names = KeyPaste.names.mapValues { (_, m) ->
            when (m) {
                is KeyPaste.NameMeaning.Service -> m.service.word
                KeyPaste.NameMeaning.AskBrave -> "ask:brave"
                is KeyPaste.NameMeaning.Server -> m.server.label
            }
        }
        assertEquals(kit["names"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }, names)
        assertEquals(kit.s("dottedKey"), KeyPaste.dottedKey.pattern)
        assertEquals(kit.s("addressShape"), PastedAddress.shape.pattern)
        assertEquals(kit["addressSuffixes"]!!.jsonArray.map { it.jsonPrimitive.content }, PastedAddress.suffixes)
        assertEquals(kit["keySuffixes"]!!.jsonArray.map { it.jsonPrimitive.content }, PastedAddress.keySuffixes)
    }

    @Test fun theSingleFieldGuessesFromThePrefixOnly() {
        for (g in kit["guesses"]!!.jsonArray.map { it.jsonObject }) {
            val value = g.s("value")!!
            assertEquals("guess of ${value.trim()}", g.s("guess"), KeyPrefix.guess(value)?.word)
        }
    }

    private val cases get() = kit["cases"]!!.jsonArray.map { it.jsonObject }

    /** Every case at once, so a broken rule shows every row it moves. */
    @Test fun everyCaseParsesToItsRows() {
        assertEquals(278, cases.size)
        val wrong = cases.mapNotNull { c ->
            val expected = c["found"]!!.jsonArray.map { f -> f.jsonObject.mapValues { (_, v) -> v.jsonPrimitive.contentOrNull } }.map { f -> f.filter { (k, v) -> v != null || k == "name" } }
            val result = KeyPaste.parse(c.s("input")!!)
            val got = result.found.map(::row)
            if (got == expected && result.ignoredLines == c["ignoredLines"]!!.jsonPrimitive.int) null
            else "${c.s("note")}\n  expected $expected, ignored ${c["ignoredLines"]}\n  got      $got, ignored ${result.ignoredLines}"
        }
        assertTrue("${wrong.size} of ${cases.size} cases:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** The box draws bars for everything but the keys: each key where it was in the line, nothing for what has no width. */
    @Test fun theDrawingLinesUpWithTheText() {
        for (d in kit["drawings"]!!.jsonArray.map { it.jsonObject }) {
            val drawn = KeyPaste.redact(d.s("input")!!).lines.map { line -> line.segments.map { s -> when (s) {
                is KeyPaste.RedactedLine.Segment.Bar -> "bar ${s.width}"
                KeyPaste.RedactedLine.Segment.Space -> "space"
                is KeyPaste.RedactedLine.Segment.Key -> s.key
            } } }
            assertEquals(d.s("note"), d["lines"]!!.jsonArray.map { l -> l.jsonArray.map { it.jsonPrimitive.content } }, drawn)
        }
        for (c in cases) {
            val keys = KeyPaste.redact(c.s("input")!!).lines.flatMap { it.segments }.filterIsInstance<KeyPaste.RedactedLine.Segment.Key>().filter { it.found != null }.map { it.key }
            assertEquals(c.s("note"), c["found"]!!.jsonArray.map { it.jsonObject.s("key")!! }.filter { it.isNotEmpty() }, keys)
        }
    }

    @Test fun aDecoySecretNeverReachesARowOrTheDrawing() {
        val decoys = listOf("AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI", "ghp_", "github_pat_", "sk-admin-", "sk-ant-admin01-", "TESTpass", "eyJ")
        for (c in cases) {
            val layout = KeyPaste.redact(c.s("input")!!)
            val held = layout.result.found.map { it.key } + layout.lines.flatMap { it.segments }.filterIsInstance<KeyPaste.RedactedLine.Segment.Key>().map { it.key }
            assertFalse("${c.s("note")}: $held", held.any { key -> decoys.any { it in key } })
        }
        // github is named; its token is not kept
        val result = KeyPaste.parse("HOME=/Users/someone\nGITHUB_TOKEN=ghp_EXAMPLEexampleEXAMPLEexample012345\n")
        assertEquals(listOf(""), result.found.map { it.key }); assertEquals(1, result.ignoredLines)
        assertFalse(result.toString().contains("ghp_EXAMPLE")); assertFalse(result.toString().contains("someone"))
    }

    @Test fun aFoundRowNeverPrintsItsKey() {
        // A row in a log or a crash report carries the last four only.
        val r = KeyPaste.parse("OPENROUTER_API_KEY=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\n")
        assertEquals(1, r.found.size)
        assertFalse(r.toString().contains("sk-or-v1-0a1b"))
    }
}
