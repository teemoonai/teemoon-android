// ports: teemoon/Chat/ChatTitle.swift (iOS v1.3.0; ChatTitleSanitiser.isEmojiPart)
package ai.teemoon.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sanitiser's step 5 needs Unicode's Emoji property, which Swift has as `Unicode.Scalar.Properties.isEmoji` and the
 * Android runtime may not (java.lang.Character.isEmoji is JDK 21+). [EmojiTable] carries it as ranges, generated from Unicode 16.
 * This holds the table to Unicode 16's published Emoji property (`unicode/emoji-16.0.txt`), scalar by scalar, and not to the
 * build JDK's: each JDK knows its own Unicode version, so a newer JDK (25.0.5 knows emoji Unicode 16 doesn't) failed a table
 * that is right (parity round, 2026-12-17: the cloud builds on JDK 25). The app's behaviour is the table's, unchanged.
 * The kit's emoji cases (flag-and-castle, emoji-only, keycap in ChatTitleKitTest) hold the rule's use of it.
 */
class ChatTitleEmojiTest {
    /** Unicode 16's Emoji=Yes code points, from the vendored data file. */
    private val unicode16: Set<Int> by lazy {
        val text = javaClass.classLoader!!.getResource("unicode/emoji-16.0.txt")!!.readText()
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.flatMap { line ->
            val (a, b) = line.split("..").let { it[0].toInt(16) to (it.getOrNull(1) ?: it[0]).toInt(16) }
            (a..b).asSequence()
        }.toSet()
    }

    @Test fun theTableIsUnicode16sEmojiPropertyAboveLatin1() {
        assertTrue("the data file reads", unicode16.size > 1000 && 0x1F600 in unicode16 && 0x1FAE9 in unicode16)
        val wrong = (0x100..0x10FFFF).filter { EmojiTable.isEmoji(it) != (it in unicode16) }
        assertTrue("table and Unicode 16's Emoji property disagree at " + wrong.take(10).joinToString { Integer.toHexString(it) }, wrong.isEmpty())
    }

    @Test fun theRuleRemovesPictographsModifiersSelectorsJoinersAndKeycapsOnly() {
        for (cp in listOf(0x1F3F0, 0x1F1F5, 0x1F600, 0x2764, 0x2B50, 0x1F3FD, 0xFE0F, 0xFE00, 0x200D, 0x20E3)) assertTrue(Integer.toHexString(cp), ChatTitleSanitiser.isEmojiPart(cp))
        // Emoji=yes but at or below U+00FF: digits, #, *, (c), (r) stay in a title (the keycap's "1" survives)
        for (cp in listOf('0'.code, '9'.code, '#'.code, '*'.code, 0xA9, 0xAE)) assertFalse(Integer.toHexString(cp), ChatTitleSanitiser.isEmojiPart(cp))
        for (cp in listOf('a'.code, 0xE9, 0x4E2D, 0x2022)) assertFalse(Integer.toHexString(cp), ChatTitleSanitiser.isEmojiPart(cp))
    }

    @Test fun aKeycapAndAJoinedFamilyReduceToTheirText() {
        assertEquals("1 lisbon tips", ChatTitleSanitiser.title("1️⃣ lisbon tips"))
        assertEquals("trip", ChatTitleSanitiser.title("👨‍👩‍👧 trip"))
        assertEquals("trip", ChatTitleSanitiser.title("👍🏽 trip"))
    }
}
