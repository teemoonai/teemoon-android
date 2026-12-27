package ai.teemoon.app

// Generated chat titles on a device (docs/CHAT_TITLES.md @ iOS; Android ff618fed + cff4b28c), over the
// in-process fake wire only: no key, no live provider. The JVM suites (ChatTitleRequestTest, ChatTitleWiringTest,
// RenameStateTest, ChatTitleRenameSnapshotTest) pin the rules and the drawings; this walks what a person does and sees —
// the title request after the first reply on the chat's own place, the setting, rename from the list and from the title,
// the developer card, and the on-device leave rule.
//
// The cloud cases use the seeded OpenAI-compatible place (`seed_local_endpoint`, a home server at 127.0.0.1): it takes the
// same HTTP path as a cloud place (ChatTitleRequest.liveTransport; only an on-device place is held), and a cloud preset's
// endpoint is fixed, so it cannot point at the fake. The fake runs inside the test process on 127.0.0.1: no adb reverse.
//
// No step goldens: the rename sheet and menus are drawn by Paparazzi (ChatTitleRenameSnapshotTest) in three appearances,
// and new device baselines would need recording on the AVD and the Pixel first.

import ai.teemoon.chat.ChatDatabase
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.ChatTitlePrompt
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.providers.LocalModelStorage
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToLog
import androidx.compose.ui.text.TextRange
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TitlesJourneyTest {
    @get:Rule(order = 0) val compose = emptyComposeRule()
    @get:Rule(order = 2) val pageSizeDialog = PageSizeDialogRule()
    /** What the user was looking at when a journey failed: a screenshot under files/journeys and the semantics tree in logcat (JOURNEY). */
    @get:Rule(order = 1) val onFailure = object : TestWatcher() {
        override fun failed(e: Throwable?, description: Description) {
            runCatching { compose.onRoot(useUnmergedTree = true).printToLog("JOURNEY") }
            runCatching {
                val bmp = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                val dir = File(ctx.getExternalFilesDir(null), "journeys").apply { mkdirs() }
                File(dir, "TitlesJourneyTest." + description.methodName + ".png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
    private val ins get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = ins.targetContext
    private val appState get() = (ctx.applicationContext as TeemoonApplication).state!!
    private var scenario: ActivityScenario<MainActivity>? = null
    private var server: FakeSseServer? = null
    // The scenario is closed by the next launch, not here: @After runs before the failure watcher, and it needs the screen.
    // No setting is saved and put back: the e2e app (ai.teemoon.e2e) is its own package, installed fresh for the run and
    // uninstalled after, so nothing here is the owner's. AppState does not exist until MainActivity first starts (the first
    // run on the Pixel, 2026-11-30: every case failed on a null state in @Before), so each launch sets what a case needs.
    @After fun tearDown() { server?.close() }
    /**
     * The first send asks for notifications (the turn's foreground service), and the system's dialog takes the window's focus:
     * on the Pixel (2026-11-30) the reply and the title landed under it, and every wait on the chat timed out. A fresh e2e
     * install has not been asked, so grant it here, as SendMotionTest does (NotificationPermissionJourneyTest owns the ask).
     */
    @Before fun grantNotifications() {
        ins.uiAutomation.grantRuntimePermission(ctx.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
    }

    /** The app's state, starting the app once if nothing has yet (a case that needs it before its own launch). */
    private fun ensureState() {
        if ((ctx.applicationContext as TeemoonApplication).state != null) return
        scenario?.close()
        scenario = ActivityScenario.launch(Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); putExtra(UiTestSeeding.EXTRA_FLAG, true); putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)
        })
        waitFor("the app's state") { (ctx.applicationContext as TeemoonApplication).state != null }
    }

    // MARK: finding things

    private fun tagExists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun exists(text: String) = compose.onAllNodes(hasText(text, substring = true) or hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty()
    private fun countOf(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().size
    /** A chats-list row whose title is exactly [title] (the row's other texts are its time and preview). */
    private fun row(title: String) = hasAnyAncestor(hasTestTag("threads.list")) and hasText(title)
    private fun rowShows(title: String) = compose.onAllNodes(row(title)).fetchSemanticsNodes().isNotEmpty()
    /** The chat's header (the title block) reading exactly [title]. */
    private fun headerShows(title: String) = compose.onAllNodes(hasTestTag("chat.titleBlock") and hasText(title)).fetchSemanticsNodes().isNotEmpty()
    private val inPopup = hasAnyAncestor(isPopup())
    private val renameField = hasSetTextAction() and hasAnyAncestor(hasTestTag("rename.field"))

    /** waitUntil that says what it was waiting for: a bare timeout explains nothing on a phone. */
    private fun waitFor(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        try { compose.waitUntil(timeoutMs) { runCatching(cond).getOrDefault(false) } }
        catch (e: ComposeTimeoutException) { throw AssertionError("timed out after $timeoutMs ms waiting for $what", e) }
    }
    /** [cond] holds at every look for [ms]: "nothing happens while…" assertions. */
    private fun holdsFor(what: String, ms: Long, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { assertTrue(what, cond()); Thread.sleep(250) }
    }
    private fun settle(ms: Long = 600) { compose.waitForIdle(); Thread.sleep(ms) }
    // No system back anywhere here: on the Pixel (2026-11-30) a global BACK from the chats list left the e2e app, and the
    // owner's own app came to the front under the test. Every way out is the app's own control.
    private fun tapLastDescribed(label: String) {
        waitFor("\"$label\"") { compose.onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().isNotEmpty() }
        val all = compose.onAllNodes(hasContentDescription(label)); all[all.fetchSemanticsNodes().size - 1].performClick(); settle()
    }
    private fun hideKeyboard() {
        scenario!!.onActivity { a -> androidx.core.view.WindowCompat.getInsetsController(a.window, a.window.decorView).hide(WindowInsetsCompat.Type.ime()) }
        settle()
    }

    private fun threads(): List<ThreadEntity> = runBlocking { ChatRepository(ChatDatabase.get(ctx).chatDao()).threads().first() }
    /** The one chat a fresh store holds after the first send. */
    private fun onlyThread(): ThreadEntity = threads().also { assertEquals("a fresh store and one chat: ${it.map { t -> t.id }}", 1, it.size) }.single()
    private fun thread(id: String): ThreadEntity? = threads().firstOrNull { it.id == id }

    // MARK: driving

    private fun launch(server: FakeSseServer, vararg extras: Pair<String, Any>) {
        this.server = server
        val intent = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(UiTestSeeding.EXTRA_FLAG, true)
            putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)   // every journey starts from an empty store, as a fresh install would
            putExtra(UiTestSeeding.EXTRA_LOCAL_ENDPOINT, server.baseUrl)
            putExtra(UiTestSeeding.EXTRA_LOCAL_MODEL, "fake-model")
            extras.forEach { (k, v) -> when (v) { is String -> putExtra(k, v); is Boolean -> putExtra(k, v); is Int -> putExtra(k, v) } }
        }
        scenario?.close(); scenario = ActivityScenario.launch(intent)
        waitFor("the composer") { tagExists("chat.composer") }
        Thread.sleep(2_500)   // the seed runs off the main thread
        appState.settings.generatedTitlesEnabled = true   // the default; a case before this one may have turned it off
    }

    private fun send(prompt: String) {
        compose.onAllNodes(hasTestTag("chat.composer"))[0].performClick(); Thread.sleep(600)
        compose.onAllNodes(hasTestTag("chat.composer"))[0].performTextInput(prompt); Thread.sleep(300)
        compose.onAllNodes(hasTestTag("chat.send"))[0].performClick()
    }

    /** The [nth] reply (1-based) has finished: its last paragraph is on screen [nth] times and no turn is running. */
    private fun waitForReply(nth: Int = 1) {
        waitFor("reply $nth", 60_000) { countOf("Paragraph 5:") >= nth }
        waitFor("reply $nth to end", 20_000) { !tagExists("chat.stop") }
    }

    private fun openChats() {
        compose.onAllNodes(hasContentDescription("chats"))[0].performClick(); settle()
        waitFor("the chats list") { tagExists("threads.list") }
    }

    /** Long-press the row titled [title]; the menu must be a real popup holding "rename" and "delete". */
    private fun rowMenu(title: String) {
        waitFor("the row \"$title\"") { rowShows(title) }
        compose.onAllNodes(row(title))[0].performTouchInput { longClick() }
        waitFor("the row menu") { compose.onAllNodes(hasText(TitleCopy.RENAME) and inPopup).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("the row menu is not a popup window", compose.onAllNodes(hasTestTag("threads.rowMenu") and inPopup).fetchSemanticsNodes().isNotEmpty())
        assertTrue("the row menu has no delete", compose.onAllNodes(hasText(TitleCopy.DELETE) and inPopup).fetchSemanticsNodes().isNotEmpty())
        assertFalse("a long-press went straight to delete's confirm", exists("delete this chat?"))
    }

    private fun tapMenuRename() {
        compose.onAllNodes(hasText(TitleCopy.RENAME) and inPopup)[0].performClick(); settle()
        waitFor("the rename sheet") { tagExists("rename.sheet") && compose.onAllNodes(renameField).fetchSemanticsNodes().isNotEmpty() }
        settle(500)   // the sheet springs in
    }

    /**
     * Types [text] over the field's selection once the field holds the focus. Typed before that, the input was dropped
     * whole on the AVD when the class ran in a batch (the field still read the old name; 2 of 2 batch runs, 0 of 3 alone).
     */
    private fun typeOverSelection(text: String) {
        waitFor("the rename field to take the focus", 5_000) {
            compose.onAllNodes(renameField).fetchSemanticsNodes().firstOrNull()?.config?.getOrNull(SemanticsProperties.Focused) == true
        }
        compose.onAllNodes(renameField)[0].performTextInput(text)
        waitFor("the typed name in the field", 3_000) { fieldText() == text }
    }

    private fun fieldText(): String = compose.onAllNodes(renameField).fetchSemanticsNodes()[0].config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
    private fun fieldSelection(): TextRange? = compose.onAllNodes(renameField).fetchSemanticsNodes()[0].config.getOrNull(SemanticsProperties.TextSelectionRange)

    /** The field opens on [shown], all of it selected (cff4b28c: a small edit is not a retype; typing replaces it). */
    private fun assertPrefilled(shown: String) {
        assertEquals("the rename field does not open on the shown name", shown, fieldText())
        assertEquals("the shown name is not all selected", TextRange(0, shown.length), fieldSelection())
    }

    private fun tapSave() {
        compose.onAllNodes(hasText(TitleCopy.SAVE) and hasAnyAncestor(hasTestTag("rename.sheet")))[0].performClick(); settle()
        waitFor("the rename sheet to close") { !tagExists("rename.sheet") }
    }

    /** The title request the fake answered: the turn's own endpoint and model, max_tokens 1024, no tools, the title prompt. */
    private fun assertTitleRequest(s: FakeSseServer, firstUserText: String) {
        val t = s.titleRequests.single()
        assertEquals("the title request went somewhere other than the turn's endpoint", s.turnPaths.first(), t.path)
        val body = JSONObject(t.body)
        val turn = JSONObject(s.bodies.first())
        assertEquals("not the turn's model", turn.getString("model"), body.getString("model"))
        assertEquals("max_tokens", ChatTitlePrompt.maxTokens, body.getInt("max_tokens"))
        assertEquals("the title asks for 1024 tokens", 1024, body.getInt("max_tokens"))
        assertFalse("the title request carries tools: ${t.body.take(400)}", body.has("tools"))
        val messages = body.getJSONArray("messages")
        assertEquals("system + user only", 2, messages.length())
        assertEquals(ChatTitlePrompt.system, messages.getJSONObject(0).getString("content"))
        assertTrue("the user message does not start with the first question", messages.getJSONObject(1).getString("content").startsWith(firstUserText))
        assertTrue("the user message does not carry the first reply", messages.getJSONObject(1).getString("content").contains("Paragraph 0:"))
    }

    // MARK: 1. cloud title, end to end

    @Test fun theFirstReplyGetsAGeneratedTitleFromTheSamePlaceOnce() {
        val s = FakeSseServer(delayMs = 6, titleReply = "Lisbon Weekend Plan!")
        launch(s)
        val prompt = "plan a long weekend in lisbon for two"
        send(prompt); waitForReply()
        waitFor("the title request", 15_000) { s.titleRequests.size == 1 }
        assertEquals("the turn went out once", 1, s.bodies.size)
        assertTitleRequest(s, prompt)
        // sanitised: lowercase, no ending punctuation
        waitFor("the header to show the generated title") { headerShows("lisbon weekend plan") }
        openChats()
        waitFor("the row to show the generated title") { rowShows("lisbon weekend plan") }
        assertFalse("the row shows the model's raw reply", compose.onAllNodes(row("Lisbon Weekend Plan!")).fetchSemanticsNodes().isNotEmpty())
        onlyThread().let { t -> assertEquals("lisbon weekend plan", t.title); assertEquals("generated", t.titleSource) }
        // back into the chat: a second reply in the same chat asks for no second title
        compose.onAllNodes(row("lisbon weekend plan"))[0].performClick(); settle()
        waitFor("the chat") { tagExists("chat.composer") && !tagExists("threads.list") }
        send("and a rainy-day backup?"); waitForReply(nth = 2)
        assertEquals("the second turn went out", 2, s.bodies.size)
        holdsFor("a second reply sent a second title request", 4_000) { s.titleRequests.size == 1 }
        assertEquals("the title moved after the second reply", "lisbon weekend plan", onlyThread().title)
    }

    // MARK: 2. the setting off

    @Test fun withTheSettingOffTheRowKeepsTheFirstWords() {
        val s = FakeSseServer(delayMs = 6, titleReply = "Lisbon Weekend Plan!")
        launch(s)
        // turned off where a person turns it off: settings → chats → generate chat titles
        compose.onAllNodes(hasContentDescription("settings"))[0].performClick(); settle()
        waitFor("settings") { exists("chats") && exists(A11yLabels.CLOSE_SETTINGS) }
        compose.onAllNodes(hasText("chats"))[compose.onAllNodes(hasText("chats")).fetchSemanticsNodes().size - 1].performClick(); settle()
        waitFor("the chats page") { tagExists("chats.generatedTitles") }
        val toggle = compose.onAllNodes(isToggleable() and hasAnyAncestor(hasTestTag("chats.generatedTitles")))[0]
        runCatching { toggle.performScrollTo() }; toggle.performClick(); settle()
        assertFalse("the toggle did not turn the setting off", appState.settings.generatedTitlesEnabled)
        tapLastDescribed("back"); waitFor("settings") { exists(A11yLabels.CLOSE_SETTINGS) }
        settle(800)   // the page's slide back to the root
        // the composer stays in the tree under the settings sheet: wait for the sheet itself to go (a tap during its
        // slide was lost on the Pixel, and the send then went out from under the sheet)
        repeat(3) { if (exists(A11yLabels.CLOSE_SETTINGS)) { tapLastDescribed(A11yLabels.CLOSE_SETTINGS); Thread.sleep(800) } }
        waitFor("the chat again, settings closed") { tagExists("chat.composer") && !exists(A11yLabels.CLOSE_SETTINGS) && !tagExists("chats.generatedTitles") }
        val prompt = "plan a long weekend in lisbon for two"
        send(prompt); waitForReply()
        holdsFor("a title was asked for with the setting off", 5_000) { s.titleRequests.isEmpty() }
        assertEquals("only the turn reached the wire", 1, s.bodies.size)
        openChats()
        waitFor("the row to show the first words") { rowShows(prompt) }
        onlyThread().let { t -> assertNull("a title was stored", t.title); assertNull(t.titleSource) }
    }

    // MARK: 3. rename from the chats list

    @Test fun renameFromTheChatsListAndClearBackToTheFirstWords() {
        val s = FakeSseServer(delayMs = 6, titleReply = "Lisbon Weekend Plan!")
        launch(s)
        val prompt = "plan a long weekend in lisbon for two"
        send(prompt); waitForReply()
        waitFor("the title request", 15_000) { s.titleRequests.size == 1 }
        openChats()
        rowMenu("lisbon weekend plan"); tapMenuRename()
        assertPrefilled("lisbon weekend plan")
        // typed over the selection, as a thumb would: the selected name is replaced, not appended to
        typeOverSelection("porto trip")
        assertEquals("typing did not replace the selected name", "porto trip", fieldText())
        tapSave()
        waitFor("the row to show the new name") { rowShows("porto trip") }
        onlyThread().let { t -> assertEquals("porto trip", t.title); assertEquals("manual", t.titleSource) }
        // cleared: the row shows the first words again, and the chat stays manual (never auto-titled)
        rowMenu("porto trip"); tapMenuRename()
        assertPrefilled("porto trip")
        compose.onAllNodes(renameField)[0].performTextClearance(); Thread.sleep(300)
        tapSave()
        waitFor("the row to show the first words again") { rowShows(prompt) }
        onlyThread().let { t -> assertNull("a cleared name was stored", t.title); assertEquals("cleared stays manual", "manual", t.titleSource) }
        // a later reply in that chat asks for nothing
        compose.onAllNodes(row(prompt))[0].performClick(); settle()
        waitFor("the chat") { tagExists("chat.composer") && !tagExists("threads.list") }
        send("and a rainy-day backup?"); waitForReply(nth = 2)
        holdsFor("a renamed-then-cleared chat asked for a title", 4_000) { s.titleRequests.size == 1 }
    }

    /**
     * The rule that makes "no title request afterwards" mean something: a chat renamed and cleared BEFORE its first reply
     * ends is manual when the reply lands, so the one moment a title is due passes with no request (ChatTitleTrigger:
     * effectiveSource MANUAL). The reply is held at its first word until the test lets it go, so both renames happen while the turn is
     * out however slow the screen is (it was a fixed 15 s, which a slow emulator's two renames outlasted).
     */
    @Test fun aChatRenamedAndClearedBeforeItsFirstReplyIsNeverTitled() {
        val s = FakeSseServer(delayMs = 6, pauseAfterChunks = 1, titleReply = "Lisbon Weekend Plan!")
        launch(s)
        val prompt = "plan a long weekend in lisbon for two"
        send(prompt)
        waitFor("the turn to go out") { s.bodies.size == 1 && s.streamHeld && tagExists("chat.stop") }
        openChats()
        rowMenu(prompt); tapMenuRename()
        assertPrefilled(prompt)
        typeOverSelection("porto trip")
        tapSave()
        waitFor("the row to show the new name") { rowShows("porto trip") }
        rowMenu("porto trip"); tapMenuRename()
        compose.onAllNodes(renameField)[0].performTextClearance(); Thread.sleep(300)
        tapSave()
        waitFor("the row to show the first words again") { rowShows(prompt) }
        assertTrue("the reply went on before the renames were done", s.streamHeld && s.titleRequests.isEmpty() && countOf("Paragraph 5:") == 0)
        // back into the chat by its row (the list's own way out), while the reply is still held
        compose.onAllNodes(row(prompt))[0].performClick(); settle()
        waitFor("the chat") { tagExists("chat.composer") && !tagExists("threads.list") }
        s.releaseStream()
        waitForReply()
        holdsFor("a chat cleared to manual before its first reply was auto-titled", 5_000) { s.titleRequests.isEmpty() }
        onlyThread().let { t -> assertNull(t.title); assertEquals("manual", t.titleSource) }
        openChats()
        assertTrue("the row does not show the first words", rowShows(prompt))
    }

    // MARK: 4. rename from the chat's title

    @Test fun renameFromTheChatTitleStaysAboveTheKeyboardAndATapStillOpensTrust() {
        val s = FakeSseServer(delayMs = 6, titleReply = "Lisbon Weekend Plan!")
        launch(s)
        send("plan a long weekend in lisbon for two"); waitForReply()
        waitFor("the header to show the generated title", 15_000) { headerShows("lisbon weekend plan") }
        compose.onAllNodes(hasTestTag("chat.titleBlock"))[0].performTouchInput { longClick() }
        waitFor("the title menu") { compose.onAllNodes(hasText(TitleCopy.RENAME) and inPopup).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("the title menu is not a popup window", compose.onAllNodes(hasTestTag("chat.titleMenu") and inPopup).fetchSemanticsNodes().isNotEmpty())
        assertFalse("a long-press on the title opened the trust sheet", countOf("on your own machine") >= 2)
        tapMenuRename()
        assertPrefilled("lisbon weekend plan")   // read before any tap: a tap in the field places the caret
        // the keyboard: RenameSheetContent asks for no focus (ff618fed), so it comes up when the field is tapped
        Thread.sleep(1_000)
        val raisedItself = imeVisible()
        Log.w("teemoon", "[titles] the keyboard ${if (raisedItself) "came up with the sheet" else "waited for a tap in the field"}")
        if (!raisedItself) { compose.onAllNodes(renameField)[0].performClick(); settle() }
        waitFor("the keyboard", 5_000) { imeVisible() }
        settle(800)   // the IME's slide and the sheet's answer to it
        val field = compose.onAllNodes(renameField).fetchSemanticsNodes()[0].boundsInWindow
        val (windowH, imeBottom) = windowAndIme()
        assertTrue("the field (bottom ${field.bottom}) is under the keyboard (top ${windowH - imeBottom} of $windowH)", field.bottom <= windowH - imeBottom)
        assertTrue("the field is off the top of the window: $field", field.top >= 0f)
        compose.onAllNodes(renameField)[0].performTextReplacement("lisbon in may"); Thread.sleep(300)
        tapSave()
        waitFor("the header to show the new name") { headerShows("lisbon in may") }
        onlyThread().let { t -> assertEquals("lisbon in may", t.title); assertEquals("manual", t.titleSource) }
        // a plain tap on the title is still the trust ladder; a home server's sheet is "on your own machine"
        if (imeVisible()) { hideKeyboard(); waitFor("the keyboard to go", 5_000) { !imeVisible() } }
        compose.onAllNodes(hasTestTag("chat.titleBlock"))[0].performClick(); settle()
        waitFor("the trust sheet") { countOf("on your own machine") >= 2 }
        assertFalse("a tap opened the title menu", compose.onAllNodes(hasTestTag("chat.titleMenu") and inPopup).fetchSemanticsNodes().isNotEmpty())
        assertFalse("a tap opened rename", tagExists("rename.sheet"))
        assertEquals("one title request in all", 1, s.titleRequests.size)
    }

    private fun windowAndIme(): Pair<Int, Int> {
        var h = 0; var ime = 0
        scenario!!.onActivity { a ->
            val decor = a.window.decorView
            h = decor.height
            ime = ViewCompat.getRootWindowInsets(decor)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        }
        return h to ime
    }
    private fun imeVisible(): Boolean {
        var on = false
        scenario!!.onActivity { a -> on = ViewCompat.getRootWindowInsets(a.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        return on
    }

    // MARK: 5. the developer card

    /**
     * The title request is ONE row inside the turn's card ("title request · 0.5s · 11tok"; 2026-11-30, "Bug debug shows twice"),
     * never a second card, and only once the request has its answer.
     */
    @Test fun developerModeShowsTheTitleRequestAsARowInTheTurnsCard() {
        // the title's answer is held 4 s: the row must describe the request once it has its answer, not before
        val s = FakeSseServer(delayMs = 6, titleReply = "Lisbon Weekend Plan!", titleDelayMs = 4_000)
        launch(s, UiTestSeeding.EXTRA_DEVELOPER to true)
        send("plan a long weekend in lisbon for two"); waitForReply()
        waitFor("the turn's debug card") { tagExists("chat.debugCard") }
        val titleRow = hasTestTag("chat.debugCard.titleRequest") and hasAnyAncestor(hasTestTag("chat.debugCard"))
        waitFor("the title request to go out", 10_000) { s.titleRequests.size == 1 }
        assertFalse("the title row stood before the title request had its answer", compose.onAllNodes(titleRow, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        waitFor("the title request row", 20_000) { compose.onAllNodes(titleRow, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("the row does not start \"title request\"",
            compose.onAllNodes(hasText("title request", substring = true) and hasAnyAncestor(hasTestTag("chat.debugCard.titleRequest")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        // one card: the fade wrapper and the card inside share the tag, so count the outermost
        val cards = compose.onAllNodes(hasTestTag("chat.debugCard") and !hasAnyAncestor(hasTestTag("chat.debugCard")), useUnmergedTree = true).fetchSemanticsNodes().size
        assertEquals("one developer card under the reply", 1, cards)
        assertFalse("a second card for the title request", tagExists("chat.titleRequestCard"))
        waitFor("the header to show the generated title") { headerShows("lisbon weekend plan") }
    }

    // MARK: 6. on-device: no title in 1.2.0

    /**
     * The phone's model, equipped from weights already on disk, or staged from /data/local/tmp/<bundle file> (adb push; the
     * e2e app is uninstalled after every device.sh run, so its own files never survive). Never fetched from the network:
     * these journeys stay offline. Skips on an emulator (CPU LiteRT: minutes a turn) and without weights.
     */
    private fun launchOnDevice() {
        assumeTrue("an emulator cannot run on-device turns meaningfully", !Build.FINGERPRINT.contains("generic") && !Build.MODEL.contains("SDK"))
        val dir = File(ctx.filesDir, "LocalModels")
        fun hasWeights() = dir.walkTopDown().any { it.name.endsWith(".litertlm") && !it.name.endsWith(".part") }
        if (!hasWeights()) {
            ensureState()
            val model = appState.localCatalog.first()
            val staged = "/data/local/tmp/${model.fileName}"
            val listed = ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand("ls $staged")).use { it.readBytes().decodeToString() }.trim()
            // BundleFetch.fetch takes the staged copy (and checks its sha256) before it would ever download
            if (listed == staged) BundleFetch.fetch(model.id, model.revision, model.fileName, model.sha256, LocalModelStorage(dir).file(model)) { Log.w("teemoon", "[titles] $it") }
        }
        assumeTrue("no on-device weights here (adb push the bundle to /data/local/tmp first)", hasWeights())
        scenario?.close()
        scenario = ActivityScenario.launch(Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra(UiTestSeeding.EXTRA_FLAG, true); putExtra(UiTestSeeding.EXTRA_ON_DEVICE, true); putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)
        })
        waitFor("the composer", 30_000) { tagExists("chat.composer") }
        Thread.sleep(2_500)   // the seed runs off the main thread
        appState.settings.generatedTitlesEnabled = true
        assumeTrue("the seed equipped no on-device model", appState.selected?.isLocal == true)
    }

    /**
     * 1.2.0 generates no title for an on-device chat (the maintainer, in review and ios, 2026-12-10: "No on-device titles in 1.2.0 … Both apps,
     * for parity"): after the reply, with the chat open, and after leaving it for a new chat, nothing is asked and the chat keeps
     * its first-words title.
     */
    @Test fun anOnDeviceChatGetsNoTitleOpenOrLeft() {
        launchOnDevice()
        send("name three colours of the rainbow, one line")
        waitFor("the on-device turn to start", 60_000) { tagExists("chat.stop") }
        waitFor("the on-device reply to end", 240_000) { !tagExists("chat.stop") }
        val tid = onlyThread().id
        holdsFor("an on-device title was asked with the chat open", 5_000) {
            appState.openChats[tid]?.state?.value?.titleRequestDebugInfo == null && thread(tid)?.title == null
        }
        openChats()
        compose.onAllNodes(hasContentDescription("new chat"))[0].performClick(); settle()
        waitFor("the new chat") { tagExists("chat.composer") && !tagExists("threads.list") }
        holdsFor("an on-device title was asked after leaving the chat", 10_000) {
            appState.openChats[tid]?.state?.value?.titleRequestDebugInfo == null && thread(tid)?.title == null
        }
    }
}
