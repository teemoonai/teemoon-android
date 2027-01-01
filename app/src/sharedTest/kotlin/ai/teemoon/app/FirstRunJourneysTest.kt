package ai.teemoon.app

import ai.teemoon.providers.Provider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import java.io.File
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstRunJourneysTest : Journey() {
    /** Opens "connect a computer" from where and types [host] (http unless "use https" is on), then connects. */
    private fun connectAndFetch(host: String) {
        tapTag("chat.whereChip"); tap("connect a computer")
        waitUntil(10_000) { tagExists("computer.address") }
        compose.onAllNodesWithTag("computer.address")[0].performTextInput(host); settle(500)
        tapTag("form.connect")
    }
    private fun sendEnabled() = compose.onAllNodesWithTag("chat.send").fetchSemanticsNodes().firstOrNull()
        ?.config?.getOrNull(SemanticsProperties.Disabled) == null
    /** Nothing configured. From the where sheet: connect a computer, connect, pick one of its models, save — and the next message goes to it. */
    @Test fun connectAComputerFromWhereAndChatOnIt() {
        launch()
        tapTag("chat.whereChip"); golden("connect.where-sheet"); tap("connect a computer")
        waitUntil(10_000) { tagExists("computer.address") }
        tapTag("form.advanced"); waitUntil(5_000) { tagExists("form.label") }
        compose.onAllNodesWithTag("form.label")[0].performTextInput("loop"); tapTag("form.advanced")
        val address = compose.onAllNodesWithTag("computer.address")[0]
        address.performTextInput("127.0.0.1:1/v1"); settle(500)
        golden("connect.form-filled")   // before the real port goes in: the golden must not carry a port that changes per run
        address.performTextClearance(); address.performTextInput(server.baseUrl.removePrefix("http://")); settle(500)
        tapTag("form.connect")
        waitUntil(30_000) { exists("fake-model") }
        tap("fake-model"); tap("save")
        // From FIRST RUN a save ends the sheet, not just the push (iOS): the user came to start chatting, and the
        // composer with the chip naming the new model is that. (So does one from a populated sheet since 1.2.2; settings' own forms return to their list.)
        // the form's own field gone, not only its "save": a saved form shows its check while it closes, and the picture was taken of that
        waitUntil(10_000) { !tagExists("computer.address") && !exists("save") && !exists("ready now") && !exists("start here") }
        golden("connect.chip-names-the-place")
        assertTrue("the chip does not name the new place's model", compose.onAllNodesWithTag("chat.whereChip").fetchSemanticsNodes().isNotEmpty() && exists("fake-model"))
        send("hello"); waitForReply(); golden("connect.reply", settleMs = 2_000)
    }
    /**
     * A4 (docs/USE_CASES.md). Add a cloud key from Where: cloud filter → the near.ai row ("add key") → paste → save. The
     * sheet comes back ON THE CLOUD FILTER, near.ai is ready, and its get row no longer says "add key". Reported on the
     * Pixel 2026-10-04 as "it returns to where → all and the near.ai row still shows add key"; this is that path.
     * Offline: the key is a stand-in and nothing here needs near.ai to answer (the count may not load; "add key" must go).
     * Save checks a near.ai key against near.ai's attestation report (4c569c1f), which answers the stand-in 401 and keeps the
     * form open at "key rejected": the journeys that add one seed that check's answer (EXTRA_NEAR_KEY_CHECK, 200).
     */
    @Test fun addingACloudKeyFromWhereEndsInTheChatAndLeavesTheRowKeyed() {
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_NEAR_KEY_CHECK to 200)
        tapTag("chat.whereChip"); tap("cloud")
        waitUntil(10_000) { presetRowText("near.ai") != null }
        assertTrue("near.ai should start keyless: ${presetRowText("near.ai")}", presetRowText("near.ai")!!.contains("add key"))
        tapTag("where.preset.near.ai")
        waitUntil(10_000) { exists("add near.ai key") }
        sheetField(0).performTextInput("uitest-near-key"); settle(400)
        tap("save")
        waitUntil(15_000) { !exists("add near.ai key") }
        // a save from the where sheet ends in the chat since 1.2.2 (FormOpener.afterAdding), the sheet fully gone
        waitUntil(5_000) { !tagExists("sheet") }; settle(500)
        assertNoIncidentSheet()   // near.ai is the place now; the seeded index has no incident
        tapTag("chat.whereChip"); tap("cloud")
        waitUntil(10_000) { presetRowText("near.ai") != null }
        assertTrue("near.ai's row still says \"add key\" after its key was saved: ${presetRowText("near.ai")}", !presetRowText("near.ai")!!.contains("add key"))
        assertTrue("near.ai is not in ready now", exists("near.ai · end-to-end encrypted"))
    }
    /**
     * A4 from the ALL filter, through the same row: save ends in the chat, and the row reads keyed when the sheet is opened again.
     */
    @Test fun addingACloudKeyFromTheAllFilterLeavesTheRowKeyed() {
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_NEAR_KEY_CHECK to 200)
        tapTag("chat.whereChip")
        waitUntil(10_000) { presetRowText("near.ai") != null }
        tapTag("where.preset.near.ai")
        waitUntil(10_000) { exists("add near.ai key") }
        sheetField(0).performTextInput("uitest-near-key"); settle(400)
        tap("save")
        waitUntil(15_000) { !exists("add near.ai key") }
        waitUntil(5_000) { !tagExists("sheet") }; settle(500)
        tapTag("chat.whereChip"); waitUntil(10_000) { presetRowText("near.ai") != null }
        val row = presetRowText("near.ai")
        assertTrue("near.ai's get row still says \"add key\" after its key was saved: $row", row != null && !row.contains("add key"))
    }
    /**
     * The emulator import run (2026-11-06): the import opened inside settings at half height, "choose file…" below the
     * fold. It is its own full-height sheet over settings › chats (v9), with "choose file…" on screen.
     */
    @Test fun theImportOpensFullHeightWithChooseFileOnScreen() {
        launch(*local())
        tap("settings"); waitUntil(5_000) { exists("appearance") }
        tapLast("chats"); tapTag("chats.import"); waitUntil(5_000) { exists(ImportCopy.CHOOSE_FILE) }
        golden("import.full-height-sheet", settleMs = 1_200)
        compose.onAllNodes(hasText(ImportCopy.CHOOSE_FILE))[0].assertIsDisplayed()
    }
    /**
     * A1: nothing configured — the chip says "choose where"; send is off while the composer is empty (ChatComposer:
     * `.disabled(isPromptEmpty)`), and a typed send asks for a provider instead of going anywhere.
     */
    @Test fun withNothingConfiguredSendWaitsForAPlace() {
        launch()
        assertTrue("the chip does not ask where", exists("choose where"))
        assertFalse("send is on with an empty composer", sendEnabled())
        tapTag("chat.composer"); field(0).performTextInput("hello?"); settle(400)
        assertTrue("send is still off with text typed", sendEnabled())
        tapTag("chat.send")
        waitUntil(5_000) { exists(ai.teemoon.providers.FirstRunScreensCopy.CHOOSE_WHERE_TITLE) }
        assertTrue("the ask offers no way in", countOf(ai.teemoon.providers.FirstRunScreensCopy.CHOOSE_WHERE) >= 2)   // the alert's button and the chip
        assertEquals("a message went out with nowhere to go", 0, server.turnBodies.size)
    }
    /** A7: first run through "use a cloud api": no welcome line, the picker → near.ai → paste the key → save ends in the chat, the chip naming near.ai's model. */
    @Test fun firstRunThroughACloudKeyEndsInTheChat() {
        launch(UiTestSeeding.EXTRA_NEAR_KEY_CHECK to 200)
        // No first-run welcome line: the "choose where" chip is the prompt.
        assertFalse("the removed welcome line is back", tagExists("chat.welcome"))
        tapTag("chat.whereChip"); waitUntil(10_000) { exists("start here") }
        tap("use a cloud api")
        waitUntil(10_000) { tagExists("cloudKey.preset.near.ai") }
        tapTag("cloudKey.preset.near.ai")
        waitUntil(10_000) { exists("add near.ai key") }
        sheetField(0).performTextInput("uitest-near-key"); settle(400)
        tap("save")
        waitUntil(10_000) { !exists("add near.ai key") && !exists("start here") && !exists("ready now") }
        assertTrue("the chip does not name near.ai's model: ${appState.providers.value.map { it.model }}", exists(NEAR_AI_ROW.replace('-', ' ')) || exists(UiTestModelsFixture.NEAR_AI_NAME))   // the shipped name, then the seeded list's
        assertTrue("first run did not end in the chat", tagExists("chat.composer") && !exists("add near.ai key"))
    }
    /** A8: a keyed setup with no key stored: the send asks for the key in the chat ("no key saved for fireworks"), and nothing goes out. */
    @Test fun aKeylessSetupAsksForAKeyInsteadOfSending() {
        File(File(ctx.filesDir, UiTestSeeding.KEY_DIR).apply { mkdirs() }, ".FIREWORKS_API_KEY").let { f -> if (f !in replacedKeys) replacedKeys[f] = f.takeIf { it.isFile }?.readText(); f.delete() }
        launch(UiTestSeeding.EXTRA_PRESETS to "fireworks")
        send("hello?")
        waitUntil(10_000) { exists(ai.teemoon.providers.KeyAddCopy.missingAtSend("fireworks")) }
        assertFalse("a keyless send went out", tagExists("chat.stop"))
        assertTrue("the draft was lost", exists("hello?"))
    }
    /** A3: connect a computer, failure paths — nothing listening, and a server with no models. (Http to a public host never reaches the wire in a seeded launch, UiTestKeyWire: TeemoonHttpTest, EndpointModelCatalogTest and CleartextGateDeviceTest hold it.) */
    @Test fun connectingAComputerSaysWhyItFailed() {
        launch()
        connectAndFetch("127.0.0.1:9/v1")
        waitUntil(20_000) { exists("no reply from 127.0.0.1:9") }
        assertFalse("a failed probe can be saved", appState.providers.value.isNotEmpty())
        server.close(); server = FakeSseServer(models = emptyList())
        launch()
        connectAndFetch(server.baseUrl.removePrefix("http://"))
        waitUntil(20_000) { exists("no models were returned") }
    }
    /**
     * A5: a key the host refuses (401 on /models). Offline through "connect a computer" — the custom cloud form is
     * https-only and the fake wire is http: the first fetch learns a key is required and shows the key field; with a
     * key the host still refuses, the form says so under it, and nothing is saved.
     */
    @Test fun aRejectedKeyIsSaidAndNothingIsSaved() {
        server.close(); server = FakeSseServer(rejectKey = true)
        launch()
        connectAndFetch(server.baseUrl.removePrefix("http://"))
        waitUntil(20_000) { tagExists("key.field") }
        compose.onAllNodesWithTag("key.field")[0].performTextInput("uitest-bad-key"); settle(500)
        tapTag("form.connect")
        waitUntil(20_000) { exists("rejected this key") }
        assertTrue("a refused key left a setup behind", appState.providers.value.isEmpty())
    }
    // MARK: C9 — config problems are surfaced, never read as a first run

    /** C9: an unreadable providers.json is MOVED aside (its bytes kept) and the where sheet says so — no first-run hero. */
    @Test fun anUnreadableConfigIsKeptAndSurfacedNotReadAsAFirstRun() {
        File(ctx.filesDir, "providers.corrupt.json").delete()
        launch(UiTestSeeding.EXTRA_CONFIG to "corrupt")
        val kept = File(ctx.filesDir, "providers.corrupt.json")
        assertTrue("the unreadable file was not kept beside the config", kept.isFile && kept.readText().contains("this is not json"))
        tapTag("chat.whereChip")
        waitUntil(10_000) { exists("couldn't read your setups") }
        assertTrue("the problem banner does not say the file was kept", exists("not deleted") || exists("kept a copy"))
        assertFalse("a load failure was presented as a first run", exists("start here"))
    }
    /** C9: one connection saved twice is merged at launch, and the where sheet says what it tidied; "ok" clears it. */
    @Test fun aDuplicateConnectionIsMergedAndAnnounced() {
        launch(UiTestSeeding.EXTRA_CONFIG to "duplicates")
        assertEquals("the duplicate was not merged", 1, appState.providers.value.count { it.endpoint == Provider.fireworks.endpoint })
        tapTag("chat.whereChip")
        waitUntil(10_000) { exists("tidied up") }
        assertTrue("the notice does not say what was merged", exists("saved more than once"))
        tap("ok")
        waitUntil(5_000) { !exists("tidied up") }
    }
    /** C9: offline, the get section says why nothing can be added rather than offering adds that will fail. */
    @Test fun offlineTheWhereSheetSaysWhyNothingCanBeAdded() {
        launch(UiTestSeeding.EXTRA_PRESETS to "fireworks", UiTestSeeding.EXTRA_OFFLINE to true)   // a place, so the sheet is past first run
        tapTag("chat.whereChip")
        waitUntil(10_000) { exists("connect to a network to add cloud keys or reach home servers.") }
        assertFalse("offline, the sheet still offers a home server", exists("connect a computer"))
    }
}
