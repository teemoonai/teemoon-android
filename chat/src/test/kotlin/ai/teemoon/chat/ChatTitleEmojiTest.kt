// ports: teemoon/Chat/ChatTitle.swift (iOS v1.2.0; ChatTitleSanitiser.isEmojiPart)
package ai.teemoon.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sanitiser's step 5 needs Unicode's Emoji property, which Swift has as `Unicode.Scalar.Properties.isEmoji` and the
 * Android runtime may not (java.lang.Character.isEmoji is JDK 21+). [EmojiTable] carries it as ranges; the build JDK has the
 * property, so this holds the table to it scalar by scalar. The kit's emoji cases (flag-and-castle, emoji-only, keycap in
 * ChatTitleKitTest) hold the rule's use of it.
 */
class ChatTitleEmojiTest {
    @Test fun theTableIsTheJdksEmojiPropertyAboveLatin1() {
        val wrong = (0x100..0x10FFFF).filter { EmojiTable.isEmoji(it) != Character.isEmoji(it) }
        assertTrue("table and Character.isEmoji disagree at " + wrong.take(10).joinToString { Integer.toHexString(it) }, wrong.isEmpty())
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
