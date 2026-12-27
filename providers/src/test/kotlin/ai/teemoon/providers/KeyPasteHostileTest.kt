// android-first: iOS port pending (1.2.2)
//
// protects: "any text can be pasted into 'autodetect keys': a long or hostile one neither crashes the app nor stops it" (the 1.2.2
// review, 2026-12-22). Thousands of dots in one word overflowed the stack of the JVM's matcher and the paste crashed the app; one
// name's key and address 20,000 times over took 20 s. The shapes here are the ones that cost most; the bound is wide on purpose.
package ai.teemoon.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyPasteHostileTest {
    private val key = "TESTtest01abcdef0123456789"

    private fun read(name: String, text: String): KeyPaste.Result {
        val began = System.nanoTime()
        val result = KeyPaste.parse(text)   // a StackOverflowError is the failure
        val ms = (System.nanoTime() - began) / 1_000_000
        assertTrue("$name: ${text.length} characters took $ms ms", ms < 10_000)
        return result
    }

    @Test fun wordsOfThousandsOfDotsAreRead() {
        assertTrue(read("dots", "a.".repeat(150_000)).found.isEmpty())
        assertTrue(read("a dotted value", "X_API_KEY=" + "ab01.".repeat(60_000)).found.isEmpty())
        assertEquals(5_000, read("one line", (0 until 5_000).joinToString(" ") { "K${it}_API_KEY=TESTtest01abcdef%010d K${it}_BASE_URL=https://a$it.example/v1".format(it) }).found.size)
    }

    @Test fun oneNameThousandsOfTimesIsReadOnce() {
        val pairs = read("pairs", "FOO_API_KEY=$key\nFOO_BASE_URL=https://a.example/v1\n".repeat(20_000))
        assertEquals("one key, at the one address, and no line left over", listOf(1, 0), listOf(pairs.found.size, pairs.ignoredLines))
        assertTrue(pairs.found[0].verdict is KeyPaste.Found.Verdict.Pasted)
        // every address line is still the key's own when a first key of that name could not use it
        val later = read("later", "FOO_KEY=short\nFOO_API_KEY=$key\nFOO_BASE_URL=https://a.example/v1\n")
        assertEquals(listOf(1, 1), listOf(later.found.size, later.ignoredLines))
        val several = read("several", (0 until 20_000).joinToString("\n") { "FOO_BASE_URL=https://a$it.example/v1" } + "\nFOO_API_KEY=$key")
        assertEquals(KeyPaste.Found.Verdict.BadAddress(PastedAddress.Problem.Several), several.found.single().verdict)
    }

    /**
     * protects: the same promise (the iPhone's security review, 2026-12-23). Each shape read some part of its line, or of the paste, again for
     * every word, key, address or mark on it. The bound of two seconds is a hundred times what one pass takes.
     */
    @Test fun whatRepeatsOnALineIsReadOnce() {
        val n = 0 until 4_000
        val shapes = mapOf(
            "one dot, then one long word" to "a.b " + "TESTtest0123456789abcdefXY".repeat(3_200),
            "keys of a provider with two regions" to "# 豆包 kimi\n" + n.joinToString("\n") { "MOONSHOT_API_KEY=$key$it" },
            "keys named in chinese" to n.joinToString("\n") { "智谱 密钥：$key$it" },
            "bare keys, a region's words above" to "# 豆包 kimi\n" + n.joinToString("\n") { "sk-$key$it" },
            "names and keys on one line" to n.joinToString(" ") { "K${it}_API_KEY=$key$it" },
            "bare keys on one line" to n.joinToString(" ") { "sk-$key$it" },
            "addresses on one line" to n.joinToString(" ") { "K${it}_BASE_URL=https://h$it.example.com" } + "\nK1_API_KEY=$key",
            "full-width marks in an address" to "FOO_API_KEY=$key\nFOO_BASE_URL=https://" + "a\uFF0C".repeat(60_000),
            "marks before the key" to "智谱" + "：".repeat(80_000) + key,
            "a china word among marks" to "智谱 密钥：$key " + "a:".repeat(80_000),
        )
        val slow = shapes.mapValues { (_, text) -> val began = System.nanoTime(); KeyPaste.redact(text); (System.nanoTime() - began) / 1_000_000 }.filterValues { it > 2_000 }
        assertEquals("milliseconds for shapes that repeat", emptyMap<String, Long>(), slow)
    }

    /** protects: "a key goes only to its own provider's address". A pasted address is read strictly and never repaired into a provider's. */
    @Test fun anOddAddressIsNeverRepairedIntoAProviders() {
        fun read(address: String) = KeyPaste.parse("FOO_API_KEY=$key\nFOO_BASE_URL=$address\n").found.single().verdict
        for (bad in listOf("https://api..openai.com/v1", "https://api.openai.com:99999/v1", "https://api.openai.com:00/v1", "https://api.openai.com.", "https://${"a".repeat(64)}.example/v1")) {
            val v = KeyPaste.parse("OPENAI_API_KEY=$key\nOPENAI_BASE_URL=$bad\n").found.single().verdict
            assertEquals(bad, KeyPaste.Found.Verdict.BadAddress(PastedAddress.Problem.Unreadable), v)
        }
        assertEquals("api.openai.com.edge.example", (read("https://api.openai.com.edge.example/v1") as KeyPaste.Found.Verdict.Pasted).to.name)
    }

    @Test fun anAddressTooLongToBeOneIsUnreadable() {
        for (address in listOf("https://a.example" + "/a".repeat(100_000), "https://" + "a.".repeat(100_000) + "com")) {
            val found = read("address", "OPENAI_API_KEY=$key\nOPENAI_BASE_URL=$address").found.single()
            assertEquals(KeyPaste.Found.Verdict.BadAddress(PastedAddress.Problem.Unreadable), found.verdict)
        }
    }
}
