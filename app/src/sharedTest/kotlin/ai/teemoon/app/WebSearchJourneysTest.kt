package ai.teemoon.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchJourneysTest : Journey() {
    /** B4: a 400 with web search on offers "turn off & retry", and the retry re-asks WITHOUT the search tool and answers. */
    @Test fun aToolRefusalOffersSearchOffAndRetryAnswers() {
        keyFile(".BRAVE_API_KEY", "uitest-brave-key")
        failing(400)
        launch(*local(UiTestSeeding.EXTRA_GROUNDING to true, UiTestSeeding.EXTRA_BRAVE_ENDPOINT to "${server.baseUrl}/llm/context"))
        keepingSettings {
            send("what is the weather")
            waitUntil(30_000) { exists("http 400") && !tagExists("chat.stop") }
            tap("turn off & retry")
            waitForReply()
            assertTrue("the first request did not carry the search tool: nothing to turn off", server.turnBodies.first().contains("web_search"))
            val last = server.turnBodies.last(); val at = last.indexOf("web_search")
            assertFalse("the retry still asked for web search (${server.turnBodies.size} requests): …${if (at >= 0) last.substring((at - 300).coerceAtLeast(0), (at + 200).coerceAtMost(last.length)) else ""}…", at >= 0)
            appState.setGroundingEnabled(false)
        }
    }
    /** D3: no key — the model calls search, the offer card appears; a pasted key Brave accepts re-asks the question, and it answers. */
    @Test fun anOfferedSearchKeyIsCheckedAndTheQuestionIsAskedAgain() {
        server.close(); server = FakeSseServer(toolRound = true)
        launch(*local(UiTestSeeding.EXTRA_NO_BRAVE_KEY to true, UiTestSeeding.EXTRA_BRAVE_ENDPOINT to "${server.baseUrl}/llm/context"))
        keepingSettings {
            send("what is the weather in paris")
            waitUntil(30_000) { tagExists("chat.webOffer") && !tagExists("chat.stop") }
            setClipboard("uitest-brave-key")
            tapTag("chat.webOffer.paste")
            // the key's outcome, not the card's passing line: under a long answer the card is off screen and not composed, and the
            // line shows only until the question is asked again (it failed alone and on int while the app had done all of it)
            waitUntil(10_000) { server.searchRequests.get() >= 1 && appState.settings.braveGroundingEnabled }
            // the re-ask: a third completion, now carrying the KEYED search tool, answered (this fake calls the tool on its
            // first request only, so the re-asked turn answers straight away)
            waitUntil(30_000) { server.turnBodies.size >= 3 && !tagExists("chat.stop") && exists("Paragraph 5:") }
            assertTrue("the key was never checked with brave", server.searchRequests.get() >= 1)
            assertTrue("the re-ask went out without the search tool", server.turnBodies.last().contains("web_search"))
            appState.setBraveKey(""); appState.setGroundingEnabled(false)
        }
    }
    /** D6: search settings — a key Brave refuses is said so; a key it accepts turns search on. */
    @Test fun searchSettingsChecksTheKeyWithBrave() {
        for (rejects in listOf(true, false)) {
            server.close(); server = FakeSseServer(braveRejects = rejects)
            launch(*local(UiTestSeeding.EXTRA_NO_BRAVE_KEY to true, UiTestSeeding.EXTRA_BRAVE_ENDPOINT to "${server.baseUrl}/llm/context"))
            tap("settings"); tapLast("search")
            waitUntil(5_000) { exists("already have a key?") }
            sheetField(0).performTextInput(if (rejects) "uitest-wrong-key" else "uitest-brave-key")
            // the key is committed when the field is LEFT (SearchSettingsView: onSubmit / focus loss) — tab moves focus on
            sheetField(0).performKeyInput { pressKey(Key.Tab) }; settle(800)
            if (rejects) waitUntil(10_000) { exists("didn't recognise this key") }
            else { waitUntil(10_000) { exists("brave accepted") || appState.settings.braveGroundingEnabled }; assertTrue("an accepted key did not turn search on", appState.settings.braveGroundingEnabled) }
        }
        appState.setBraveKey(""); appState.setGroundingEnabled(false)
    }
    /** D5: with a key the web chip toggles in place, and the next turn does — then does not — ask Brave. */
    @Test fun theWebChipWithAKeyTogglesWhetherTheNextTurnSearches() {
        keyFile(".BRAVE_API_KEY", "uitest-brave-key")
        server.close(); server = FakeSseServer(toolRound = true)
        launch(*local(UiTestSeeding.EXTRA_GROUNDING to true, UiTestSeeding.EXTRA_BRAVE_ENDPOINT to "${server.baseUrl}/llm/context"))
        keepingSettings {
            send("what is the weather in paris")
            waitUntil(30_000) { server.turnBodies.size >= 2 && !tagExists("chat.stop") && exists("Paragraph 5:") }
            val searched = server.searchRequests.get()
            assertTrue("search on, yet brave was never asked", searched >= 1)
            tapTag("chat.webSearchChip")
            assertFalse("a keyed chip opened settings instead of toggling", exists("already have a key?"))
            assertFalse("the chip did not turn search off", appState.groundingEnabled.value)
            send("and in rome")
            waitUntil(30_000) { server.turnBodies.size >= 3 && !tagExists("chat.stop") }
            assertEquals("search off, yet brave was asked", searched, server.searchRequests.get())
            appState.setBraveKey(""); appState.setGroundingEnabled(false)
        }
    }
    /** D6: on a provider that searches by itself (Brave Answers), search settings says so instead of asking for a key. */
    @Test fun searchSettingsSaysWhenTheProviderSearchesItself() {
        keyFile(".BRAVE_ANSWERS_API_KEY", "uitest-brave-answers-key")
        launch(UiTestSeeding.EXTRA_PRESETS to "braveanswers", UiTestSeeding.EXTRA_NO_BRAVE_KEY to true)
        tap("settings"); tapLast("search")
        waitUntil(5_000) { exists("search is built in here") }
        assertFalse("built-in search still asks for a brave key", exists("already have a key?"))
    }
}
