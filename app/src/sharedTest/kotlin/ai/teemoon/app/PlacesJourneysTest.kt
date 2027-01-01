package ai.teemoon.app

import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereProviderPresentation
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacesJourneysTest : Journey() {
    private fun browseFetches(): Int = appLog().count { it.contains("[browse] Fireworks:") }
    /** A place's row on places & keys, scrolled to. */
    private fun openRow(title: String) { compose.onAllNodes(hasText(title))[0].performScrollTo().performClick(); compose.waitForIdle() }
    /** What the where chip says: its content description ("model · place", WhereChip) and any text merged into it. */
    private fun chipText(): String = compose.onAllNodesWithTag("chat.whereChip").fetchSemanticsNodes().firstOrNull()?.config?.let { c ->
        (c.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + c.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" | ")
    }.orEmpty()
    /** C3: each filter shows exactly its locality's ready rows — phone, home, cloud — and "all" shows them all. */
    @Test fun theWhereFiltersShowExactlyTheirLocality() {
        keyFile(".NEAR_AI_API_KEY", "uitest-near-key")
        launch(*local(UiTestSeeding.EXTRA_PRESETS to "nearai"))
        tapTag("chat.whereChip")
        val cloud = NEAR_AI_ROW; val home = "fake-model"
        waitUntil(10_000) { exists(home) && exists(cloud) }
        tap("home"); settle(500)
        assertTrue("home lost its machine", exists(home)); assertFalse("home shows the cloud place", exists("near.ai · end-to-end encrypted"))
        tap("cloud"); settle(500)
        assertTrue("cloud lost near.ai", exists("near.ai · end-to-end encrypted")); assertFalse("cloud shows the home machine", exists("$home") && compose.onAllNodes(hasText(home)).fetchSemanticsNodes().any { it.boundsInRoot.top > 0 && it.boundsInRoot.height > 0 && exists("lm studio") })
        tap("all"); settle(500)
        assertTrue("all is missing a place", exists(home) && exists("near.ai · end-to-end encrypted"))
    }
    /**
     * C5: edit a place — rename it, and delete it from places & keys (asked first; keep keeps it). A home machine's row
     * is titled by its HOST (PlaceManageRow's rule, as on iOS), so the row is opened by that.
     */
    @Test fun aPlaceIsRenamedAndDeletedFromPlacesAndKeys() {
        launch(*local(UiTestSeeding.EXTRA_LOCAL_NAME to "studio box"))
        tap("settings"); waitUntil(5_000) { exists("appearance") }
        tapLast("places & keys")
        waitUntil(5_000) { exists("127.0.0.1") }
        openRow("127.0.0.1"); waitUntil(5_000) { exists("computer") && exists("save") }
        val nameField = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().indexOfLast { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "studio box" }
        assertTrue("the edit form has no field holding the place's name", nameField >= 0)
        compose.onAllNodes(hasSetTextAction())[nameField].performTextClearance()
        compose.onAllNodes(hasSetTextAction())[nameField].performTextInput("attic server"); settle(400)
        tap("save"); settle(800)
        assertEquals("the rename did not reach the store", listOf("attic server"), appState.providers.value.map { it.name })
        // delete from the place's own form: "forget this computer" asks; cancel keeps it; "delete provider" removes it.
        // The save returns to places & keys (settings' pages are one stack now, each with its back): the row is opened
        // again from there. A "close" here found only the settings root's hidden "close settings" and did nothing.
        waitUntil(5_000) { exists("home machines") && exists("127.0.0.1") && !exists("forget this computer") }
        openRow("127.0.0.1"); compose.onAllNodes(hasText("forget this computer"))[0].performScrollTo().performClick(); settle(600)
        waitUntil(5_000) { exists("delete this provider?") }
        tapLast("cancel"); assertTrue("cancel removed the place", appState.providers.value.isNotEmpty())
        compose.onAllNodes(hasText("forget this computer"))[0].performScrollTo().performClick(); settle(600)
        waitUntil(5_000) { exists("delete this provider?") }
        tap("delete provider"); settle(800)
        assertTrue("the place survived its delete", appState.providers.value.isEmpty())
    }
    /**
     * C5: a keyed setup's key cannot be emptied from its form — the save is refused, saying why, and the key stays. To
     * revoke a key the setup is deleted (from its row on places & keys), as on iOS (NoKeySendGate: "empty-key save refused").
     */
    @Test fun aKeyedSetupRefusesToSaveWithItsKeyEmptied() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("am force-stop org.chromium.webview_shell").close()
        keyFile(".FIREWORKS_API_KEY", "uitest-fireworks-key")
        launch(UiTestSeeding.EXTRA_PRESETS to "fireworks")
        tap("settings"); waitUntil(5_000) { exists("appearance") }
        tapLast("places & keys"); waitUntil(5_000) { exists("fireworks") }
        openRow("fireworks"); waitUntil(5_000) { exists("provider") && exists("save") }
        val texts = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty() }
        val keyField = texts.indexOfLast { it == "uitest-fireworks-key" || (it.isNotEmpty() && it.all { c -> c == '•' }) }
        assertTrue("no field holds the key: ${texts.size} fields", keyField >= 0)
        compose.onAllNodes(hasSetTextAction())[keyField].performTextClearance(); settle(400)
        // the form is the sheet's one page (FormOpener), and its button is the first "save" on it
        tap("save"); settle(1_000)
        assertTrue("the refusal does not say why", exists("enter your fireworks api key to save this setup."))
        assertTrue("the form closed on a refused save", exists("save") && exists("provider"))
        assertTrue("the stored key was lost to a refused save", appState.credentials.credential(appState.providers.value.first()).isNotEmpty())
    }
    /**
     * seen on a Pixel (FormOpener): settings › places & keys › a row, then back, returns to the page at
     * its own height — not the where sheet at half height with a judder behind the push.
     */
    @Test fun cancellingAnEditFromPlacesAndKeysReturnsToIt() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("am force-stop org.chromium.webview_shell").close()
        keyFile(".FIREWORKS_API_KEY", "uitest-fireworks-key")
        launch(UiTestSeeding.EXTRA_PRESETS to "fireworks")
        tap("settings"); waitUntil(5_000) { exists("appearance") }
        tapLast("places & keys"); waitUntil(5_000) { exists("fireworks") }
        openRow("fireworks"); waitUntil(5_000) { exists("provider") && exists("save") }
        assertFalse("a second sheet: places & keys is still behind the form", tagExists("places.pickProvider")); assertEquals("one sheet", 1, compose.onAllNodesWithTag("sheet").fetchSemanticsNodes().size)
        tap("back"); waitUntil(5_000) { !exists("remove key") }
        assertFalse("back landed on the where sheet", exists("ready now"))
        assertTrue("back did not return to places & keys", tagExists("places.pickProvider") && exists("fireworks"))
        golden("keys.cancel-returns-to-places", settleMs = 1_200)
    }
    /**
     * C7: browse a keyed cloud's catalogue from where — the browser opens, a search narrows it, and picking a model
     * makes it the chat's model (the chip names it). near.ai's list is the shipped catalogue plus what the host answers.
     */
    @Test fun browsingACloudPicksAModelForTheChat() {
        keyFile(".NEAR_AI_API_KEY", "uitest-near-key")
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai")
        tapTag("chat.whereChip"); tap("cloud")
        waitUntil(10_000) { presetRowText("near.ai") != null }
        tapTag("where.preset.near.ai")
        waitUntil(20_000) { exists("search models") }
        waitUntil(30_000) { exists("uitest deepseek flash") }
        val search = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size - 1
        compose.onAllNodes(hasSetTextAction())[search].performTextInput("deepseek"); settle(1_000)
        hideKeyboard()   // the keyboard covers the rows
        val rows = compose.onAllNodes(hasText("uitest deepseek flash", substring = true)).fetchSemanticsNodes()
            .filter { it.boundsInRoot.height > 0 && it.config.getOrNull(SemanticsProperties.EditableText) == null }
        assertTrue("the search for deepseek found no row", rows.isNotEmpty())
        val picked = rows.first().config[SemanticsProperties.Text].first().text
        compose.onAllNodes(hasText(picked)).fetchSemanticsNodes().let { compose.onAllNodes(hasText(picked))[0].performClick() }; settle(1_500)
        waitUntil(10_000) { !exists("search models") }
        assertTrue("the pick did not become the chat's model: ${appState.providers.value.map { it.model }}",
            appState.providers.value.any { it.model.contains("deepseek", ignoreCase = true) && it.id == appState.selectedId.value })
    }
    /** C7: an id the list does not have is offered as typed ("use … as model id"), and using it makes it the chat's model. */
    @Test fun aTypedModelIdIsUsedWhenTheListHasNoMatch() {
        keyFile(".OPENROUTER_API_KEY", "uitest-openrouter-key")
        launch(UiTestSeeding.EXTRA_PRESETS to "openrouter")
        tapTag("chat.whereChip"); tap("cloud")
        waitUntil(10_000) { presetRowText("openrouter") != null }
        tapTag("where.preset.openrouter")
        waitUntil(20_000) { exists("search models") }
        val typed = "uitest/typed-model-zz"
        val search = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size - 1
        compose.onAllNodes(hasSetTextAction())[search].performTextInput(typed); settle(1_000)
        hideKeyboard()   // the keyboard covers the rows
        waitUntil(20_000) { exists("use “$typed” as model id") }
        tap("use “$typed” as model id")
        waitUntil(10_000) { !exists("search models") }
        assertTrue("the typed id did not become the chat's model: ${appState.providers.value.map { it.model }}",
            appState.providers.value.any { it.model == typed && it.id == appState.selectedId.value })
    }
    /**
     * C7: a catalogue that cannot be fetched says so, and "try again" fetches again. Fireworks with nothing saved from an
     * earlier visit: the browser has no list to fall back on, so the failure is the whole screen. Offline: under
     * ui-testing every cloud catalogue but near.ai's is UiTestModelsFixture's failure (a refused key), so the case no longer
     * reaches Fireworks over the real wire, as it did until 1.2.2; the fetch is still the browser's own, through the store.
     */
    @Test fun aCatalogThatFailsToLoadSaysSoAndTryAgainFetchesAgain() {
        keyFile(".FIREWORKS_API_KEY", "uitest-refused-key")
        launch(UiTestSeeding.EXTRA_PRESETS to "fireworks")
        tapTag("chat.whereChip"); tap("cloud")
        waitUntil(10_000) { presetRowText("fireworks") != null }
        forgetAppLog()
        tapTag("where.preset.fireworks")
        waitUntil(30_000) { exists("couldn't load models") }
        waitUntil(5_000) { browseFetches() >= 1 }
        val before = browseFetches()
        tapTag("modelBrowser.retry")
        // the retry FETCHES again: counted from the app's own "[browse] Fireworks: … live=failed" line. Watching the
        // failed block leave and return raced a refusal that lands within a frame.
        waitUntil(30_000) { browseFetches() > before }
        waitUntil(10_000) { exists("couldn't load models") }
        assertTrue("the failed state lost its retry", tagExists("modelBrowser.retry"))
    }
    /**
     * Opening the where sheet refreshes the catalogues, and a seeded launch's near.ai list is the fixed /v1/models body
     * (UiTestModelsFixture), never near.ai's real one: the chip names the SEEDED model.
     */
    @Test fun theWhereSheetsNearAICatalogueIsTheSeededOne() {
        keyFile(".NEAR_AI_API_KEY", "uitest-near-key")
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai")
        tapTag("chat.whereChip"); waitUntil(10_000) { exists(NEAR_AI_ROW) }
        back()
        waitUntil(20_000) { chipText().contains(UiTestModelsFixture.NEAR_AI_NAME) }
        assertTrue("the chip does not name the seeded near.ai model: ${chipText()}", chipText().contains(UiTestModelsFixture.NEAR_AI_NAME))
    }
    /** B11: the title names the model and says where it runs ("on your own machine") for a home server. */
    @Test fun theTitleNamesTheModelAndTheMachine() {
        launch(*local())
        waitUntil(10_000) { exists("on your own machine") }
        assertTrue("the chip does not name the model", exists("fake-model"))
    }
    /** H3: places & keys — no "cloud keys" while none is saved; "pick a provider instead" ends back on the page, the new row on it. */
    @Test fun placesAndKeysAddsACloudKeyToItsList() {
        launch(*local(UiTestSeeding.EXTRA_NEAR_KEY_CHECK to 200))
        tap("settings"); tapLast("places & keys")
        waitUntil(5_000) { exists("home machines") && tagExists("addKeys.card") }
        assertFalse("a section with nothing in it", exists("cloud keys"))
        tapTag("places.pickProvider")
        waitUntil(10_000) { tagExists("cloudKey.preset.near.ai") }
        assertFalse("the card is on the page before", tagExists("addKeys.card"))
        tapTag("cloudKey.preset.near.ai")
        waitUntil(10_000) { exists("add near.ai key") }
        sheetField(0).performTextInput("uitest-near-key"); settle(400)
        tap("save")   // the form is the sheet's one page: no page of the sheet under it
        waitUntil(10_000) { !exists("add near.ai key") }
        assertTrue("near.ai was not saved", appState.providers.value.any { it.endpoint.contains("near.ai") })
        waitUntil(5_000) { exists("cloud keys") && tagExists("places.pickProvider") }
    }
    /** Two places: the chip names the selected model, and picking a row on the where sheet moves it. */
    @Test fun switchingThePlaceFromTheChip() {
        keyFile(".NEAR_AI_API_KEY", "uitest-near-key")
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_PRESETS to "nearai")
        tapTag("chat.whereChip"); waitUntil(10_000) { exists(NEAR_AI_ROW) }; golden("switch.where-sheet"); tap(NEAR_AI_ROW)
        waitUntil(10_000) { compose.onAllNodesWithTag("chat.whereChip").fetchSemanticsNodes().isNotEmpty() }
        // The chip reads chipLabel since 36d7a818 (iOS WhereProviderPresentation.chipLabel): near.ai's own
        // display name for the model when a /models list is saved, the row's id-derived label only without one. So the
        // chip is held to chipLabel of the place now selected, read off the chip itself — not to the row's words.
        val picked = appState.providers.value.firstOrNull { it.id == appState.selectedId.value }
        assertTrue("picking $NEAR_AI_ROW did not select near.ai: ${picked?.endpoint}", picked != null && picked.presetMatchKey == Provider.nearAI.presetMatchKey)
        // The list behind chipLabel is the seeded /v1/models body (UiTestModelsFixture), never near.ai's real one, so the
        // chip is held to the SEEDED name: chipLabel must say it, and the chip must show it
        waitUntil(20_000) { chipText().contains(UiTestModelsFixture.NEAR_AI_NAME) }
        assertEquals("chipLabel is not the seeded near.ai name", UiTestModelsFixture.NEAR_AI_NAME, WhereProviderPresentation.chipLabel(picked!!, appState.catalogStore))
        assertTrue("the chip does not name the seeded ${UiTestModelsFixture.NEAR_AI_NAME} after picking $NEAR_AI_ROW; it says: ${chipText()}",
            chipText().contains(UiTestModelsFixture.NEAR_AI_NAME))
        assertNoIncidentSheet()   // near.ai is the place now; the seeded index has no incident
        tapTag("chat.whereChip"); tap("fake-model")
        waitUntil(10_000) { compose.onAllNodesWithTag("chat.whereChip").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("the chip does not name fake-model after switching back", exists("fake-model"))
        send("hi"); waitForReply(); golden("switch.reply", settleMs = 2_000)
    }
    /**
     * C3: "recently used" lists what has ANSWERED — nothing before the first turn, the model after — and a tap on it
     * selects it and closes the sheet back to the chat (WhereSheetView.selectRecent: activate, then dismiss). Android
     * activated and left the sheet up (reported on the Pixel, 2026-10-06).
     */
    @Test fun aModelThatAnsweredIsRecentlyUsed() {
        launch(*local())
        tapTag("chat.whereChip"); waitUntil(10_000) { exists("ready now") }
        assertFalse("recently used before anything answered", exists("recently used"))
        tap("close")
        send("hello a"); waitForReply(); waitUntil(30_000) { !tagExists("chat.stop") }
        tapTag("chat.whereChip"); waitUntil(10_000) { exists("ready now") }
        waitUntil(5_000) { exists("recently used") }
        // the row UNDER the "recently used" header (the ready-now row above it names the same model)
        val header = compose.onAllNodes(hasText("recently used")).fetchSemanticsNodes().first().boundsInRoot.bottom
        val rows = compose.onAllNodes(hasText("fake-model", substring = true))
        // the NEAREST node under the header: the chat's where chip behind the sheet names it too, lower down
        val nodes = rows.fetchSemanticsNodes()
        val below = nodes.indices.filter { nodes[it].boundsInRoot.top > header && nodes[it].boundsInRoot.height > 0 }.minByOrNull { nodes[it].boundsInRoot.top } ?: -1
        assertTrue("no row under recently used", below >= 0)
        rows[below].performClick()
        waitUntil(5_000) { !exists("ready now") }
        assertTrue("picking a recent model left the chat hidden", tagExists("chat.composer"))
    }
    /** C4: a cloud model unequipped from where leaves the list, and browsing its cloud puts it back. */
    @Test fun anUnequippedCloudModelIsReEquippedFromBrowse() {
        keyFile(".NEAR_AI_API_KEY", "uitest-near-key")
        launch(*local(UiTestSeeding.EXTRA_PRESETS to "nearai"))
        tapTag("chat.whereChip"); waitUntil(10_000) { exists(NEAR_AI_ROW) }
        compose.onAllNodes(hasText(NEAR_AI_ROW, substring = true))[countOf(NEAR_AI_ROW) - 1].performTouchInput { longClick() }; settle(600)
        tapLast("unequip")
        waitUntil(10_000) { !exists(NEAR_AI_ROW) || countOf(NEAR_AI_ROW) == compose.onAllNodesWithTag("chat.whereChip").fetchSemanticsNodes().size }
        val nearAI = appState.providers.value.first { it.isNearAI }
        val unequipped = Provider.nearAI.model
        assertFalse("the unequipped model is still equipped", unequipped in nearAI.equipped)
        tap("cloud"); tapTag("where.preset.near.ai")
        waitUntil(20_000) { exists("search models") }
        val search = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size - 1
        compose.onAllNodes(hasSetTextAction())[search].performTextInput(NEAR_AI_ROW); settle(1_000)
        hideKeyboard()   // the keyboard covers the rows
        // the browser names it as the seeded list does, the ready row by id
        val shown = UiTestModelsFixture.NEAR_AI_NAME
        val rows = compose.onAllNodes(hasText(shown, substring = true, ignoreCase = true)).fetchSemanticsNodes()
            .filter { it.boundsInRoot.height > 0 && it.config.getOrNull(SemanticsProperties.EditableText) == null }
        assertTrue("the browser does not offer the unequipped model ($shown)", rows.isNotEmpty())
        val picked = rows.first().config[SemanticsProperties.Text].first().text
        compose.onAllNodes(hasText(picked))[0].performClick(); settle(1_500)
        waitUntil(10_000) { !exists("search models") }
        assertTrue("the re-equipped model is not equipped again", unequipped in appState.providers.value.first { it.isNearAI }.equipped)
    }
    /** B11: a llama.cpp-style GGUF path is shown as the model's name — no directories, no extension. */
    @Test fun aGgufPathIsShownAsAName() {
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "/home/x/.cache/models/Qwen2.5-7B-Instruct-Q4_K_M.gguf")
        waitUntil(10_000) { exists("on your own machine") }
        assertFalse("a path leaked into the chat's header or chip", exists("/home/") || exists(".cache/models"))
        assertFalse("a file extension leaked into the chat's header or chip", exists(".gguf"))
        assertTrue("the model is not named", compose.onAllNodes(hasText("qwen2.5-7b", substring = true, ignoreCase = true)).fetchSemanticsNodes().isNotEmpty())
    }
}
