package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MatchedWordTest {
    // protects: a word written many times in a reply opens at the one the search result showed
    @Test fun theOneNearestTheMatchWins() {
        val texts = listOf("gold at the start", "x".repeat(100), "then Gold in the middle", "y".repeat(100), "gold at the end")
        assertEquals(MatchedWord.Place(0, 0), MatchedWord.nearest(texts, "gold", 0.0))
        assertEquals(MatchedWord.Place(2, 5), MatchedWord.nearest(texts, "gold", 0.5))
        assertEquals(MatchedWord.Place(4, 0), MatchedWord.nearest(texts, "gold", 1.0))
    }

    @Test fun aWordNotDrawnHasNoPlace() {
        assertNull(MatchedWord.nearest(listOf("a link's title"), "address", 0.5))
        assertNull(MatchedWord.nearest(listOf("anything"), "", 0.5))
    }
}
