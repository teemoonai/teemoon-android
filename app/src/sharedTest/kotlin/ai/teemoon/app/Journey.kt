package ai.teemoon.app

import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereProviderPresentation
import ai.teemoon.chat.ChatDatabase
import ai.teemoon.chat.ChatRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToLog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import androidx.compose.ui.test.ComposeTimeoutException
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith

/**
 * The seeded near.ai preset's row, as the where sheet labels it. DERIVED, not typed: these journeys named "glm-5.2"
 * and broke when the preset's default moved off that retired model (b760889) — nothing on the JVM could see it.
 */
internal val NEAR_AI_ROW = WhereProviderPresentation.modelLabel(Provider.nearAI)

@RunWith(AndroidJUnit4::class)
abstract class Journey {
    @get:Rule(order = 0) val compose = emptyComposeRule()
    @get:Rule(order = 3) val pageSizeDialog = PageSizeDialogRule()
    /** What the user was looking at when a journey failed: a screenshot under files/journeys and the semantics tree in logcat (JOURNEY). */
    /** Step goldens (Goldens.kt): the journey fails at its end if what the user saw at any step drifted from the recorded baseline. */
    @get:Rule(order = 2) val goldens = GoldenRule()
    protected fun golden(name: String, settleMs: Long = 800) { compose.waitForIdle(); settle(settleMs); goldens.capture(name) }
    @get:Rule(order = 1) val onFailure = object : TestWatcher() {
        override fun failed(e: Throwable?, description: Description) {
            runCatching { compose.onRoot(useUnmergedTree = true).printToLog("JOURNEY") }
            runCatching {
                val bmp = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "journeys").apply { mkdirs() }
                File(dir, description.methodName + ".png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        override fun finished(description: Description) = endEveryTurn()
    }
    protected val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    protected lateinit var server: FakeSseServer
    protected var scenario: ActivityScenario<MainActivity>? = null
    @Before fun start() { server = FakeSseServer() }
    // The scenario is NOT closed here: @After runs before the failure watcher, and the watcher needs the screen. The next
    // launch closes it, and the process ends with the class.
    @After fun stop() {
        server.close()
        // Put back any host key file a journey replaced with a fake: a staged REAL key (live_cloud_suite.sh, or a
        // hand-run capture) survived as "uitest-near-key" and every later near.ai attestation 401'd at the gateway —
        // an empty gateway card that read as an app defect for an afternoon (2026-09-24).
        replacedKeys.forEach { (f, original) -> if (original == null) f.delete() else f.writeText(original) }
        replacedKeys.clear()
    }
    protected val replacedKeys = LinkedHashMap<File, String?>()
    protected fun waitUntil(timeoutMillis: Long, condition: () -> Boolean) = compose.waitUntil(timeoutMillis) { passTime(); condition() }
    protected fun never(what: String, withinMillis: Long, condition: () -> Boolean) = try {
        waitUntil(withinMillis, condition); throw AssertionError(what)
    } catch (_: ComposeTimeoutException) { }
    protected fun tagExists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    protected fun exists(label: String) = compose.onAllNodes(hasText(label, substring = true) or hasContentDescription(label)).fetchSemanticsNodes().isNotEmpty()
    protected fun tap(label: String, index: Int = 0) {
        waitUntil(20_000) { exists(label) }
        // Scrolled into view first, as a thumb would: a sheet at its medium detent lays rows out below the fold, and a
        // click at an off-screen row's spot lands on the scrim and closes the sheet (H1's teal, F4's delete all).
        compose.onAllNodes(hasText(label, substring = true) or hasContentDescription(label))[index].let { n -> runCatching { n.performScrollTo() }; n.performClick() }
        compose.waitForIdle(); settle(600)
    }
    protected fun tapTag(tag: String) { waitUntil(20_000) { tagExists(tag) }; compose.onAllNodesWithTag(tag)[0].let { runCatching { it.performScrollTo() }; it.performClick() }; compose.waitForIdle(); settle(600) }
    protected fun field(index: Int) = compose.onAllNodes(hasSetTextAction())[index]
    /** The sheet's fields sit after the chat's composer in the tree: the LAST [count] set-text nodes are the form's. */
    protected fun sheetField(indexFromEnd: Int): SemanticsNodeInteraction { val n = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size; return compose.onAllNodes(hasSetTextAction())[n - 1 - indexFromEnd] }
    protected fun keyFile(name: String, value: String) {
        val f = File(File(ctx.filesDir, UiTestSeeding.KEY_DIR).apply { mkdirs() }, name)
        if (f !in replacedKeys) replacedKeys[f] = f.takeIf { it.isFile }?.readText()
        f.delete(); f.writeText(value)
    }
    protected fun launch(vararg extras: Pair<String, Any>) {
        val intent = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); putExtra(UiTestSeeding.EXTRA_FLAG, true)
            putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)   // every journey starts from an empty store, as a fresh install would
            putExtra(UiTestSeeding.EXTRA_AVAILABLE_MB, 8_000)   // and on a phone with room for the recommended model
            putExtra(UiTestSeeding.EXTRA_RAM_GB, 8)   // over every floor (LocalMemory.belowFloor), so the AVD heroes it as a phone would
            // the committed audits index, not the live one: no incident sheet unless a journey passes AuditsFixture.withIncident()
            AuditsFixture.clean().let { (k, v) -> putExtra(k, v as String) }
            extras.forEach { (k, v) -> when (v) { is String -> putExtra(k, v); is Boolean -> putExtra(k, v); is Int -> putExtra(k, v) } }
        }
        scenario?.close(); scenario = ActivityScenario.launch(intent)
        waitUntil(20_000) { tagExists("chat.composer") }; settle(2_500)
    }
    protected fun send(text: String) { tapTag("chat.composer"); field(0).performTextInput(text); settle(300); tapTag("chat.send") }
    protected fun waitForReply() = waitUntil(60_000) { exists("Paragraph 5:") }
    /** The merged text of the where sheet's row for [preset] (`where.preset.<name>`), or null when the row is not on screen. */
    protected fun presetRowText(preset: String): String? {
        val tag = hasTestTag("where.preset.$preset")
        if (compose.onAllNodes(tag).fetchSemanticsNodes().isEmpty()) return null
        // the tag sits on the row's column; its text is merged into the clickable row beneath it
        return compose.onAllNodes(hasAnyAncestor(tag)).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.joinToString(" ") { it.text }
    }
    private fun endEveryTurn() = InstrumentationRegistry.getInstrumentation().runOnMainSync {
        (ctx.applicationContext as TeemoonApplication).state?.openChats?.values?.forEach { it.threadDeleted() }
    }
    protected val appState get() = (ctx.applicationContext as TeemoonApplication).state!!
    /** Runs [block] and puts the user's settings back after, whatever it changed: on a phone they are the owner's. */
    protected fun <T> keepingSettings(block: () -> T): T {
        val s = appState.settings
        val prompt = s.systemPrompt; val width = s.appFontWidth; val theme = s.appTheme; val size = s.appFontSize; val design = s.appFontDesign
        try { return block() } finally { s.systemPrompt = prompt; s.appFontWidth = width; s.appTheme = theme; s.appFontSize = size; s.appFontDesign = design }
    }
    protected fun countOf(label: String) = compose.onAllNodes(hasText(label, substring = true)).fetchSemanticsNodes().size
    /** The LAST match: under a sheet the chat's own "chats" button is still in the tree, ahead of the sheet's row. */
    protected fun tapLast(label: String) { waitUntil(20_000) { exists(label) }; tap(label, index = compose.onAllNodes(hasText(label, substring = true) or hasContentDescription(label)).fetchSemanticsNodes().size - 1) }
    protected fun local(vararg more: Pair<String, Any>) = arrayOf<Pair<String, Any>>(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", *more)
    /** A system back: emulator only (StayInApp) — a test that calls it calls assumeEmulator first. */
    protected fun back() { systemBack(); compose.waitForIdle(); settle(800) }
    /** The frontmost screen's own close (the chats list's, the trust sheet's xmark): how a journey leaves a sheet on a phone. */
    protected fun tapClose() {
        waitUntil(10_000) { compose.onAllNodes(hasContentDescription("close")).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasContentDescription("close")).let { it[it.fetchSemanticsNodes().size - 1] }.performClick(); compose.waitForIdle(); settle(800)
    }
    protected fun failing(status: Int) { server.close(); server = FakeSseServer(failStatus = status, failFirst = 1) }
    /** A near.ai setup, keyed, on the seeded attestation; the committed index has no incident, so no sheet covers the chat. */
    protected fun nearAI(attestation: String) {
        keyFile(".NEAR_AI_API_KEY", "uitest-near-key"); launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_ATTESTATION to attestation)
        assertNoIncidentSheet()
    }
    /**
     * Until 2026-12-06 the journeys waited for the LIVE audits index and closed near.ai's one-time incident sheet (b253688a)
     * whenever it landed: its scrim took the next tap (addingACloudKeyFromWhere…, switchingThePlace…, recorded on the AVD).
     * Every journey now launches with the committed clean index (AuditsFixture), which is in before the first frame: a sheet
     * here is a regression, not a race.
     */
    protected fun assertNoIncidentSheet() {
        compose.waitForIdle()
        assertFalse("an incident sheet rose over a clean audits index", tagExists("incidentSheet.gotIt"))
    }
    // I5 (rotating mid-stream) is RotationJourneysTest.rotatingMidStreamKeepsTheStream: under this class's compose rule a rotation
    // resumes the keyboard-room collector inside a measure pass, which the app's own dispatcher never does (that file's header).

    protected fun setClipboard(text: String) = InstrumentationRegistry.getInstrumentation().runOnMainSync {
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("key", text))
    }
    /**
     * Taps [label] and asserts the browser opened at [host]; then comes back to the app. [inReply]: the label is looked for
     * in a reply only — 1.2.0 titles the chat from its reply (4689062c), so the title pill carries the same words, and a
     * press there opens the trust ladder.
     */
    protected fun linkOpens(label: String, host: String, inReply: Boolean = false) {
        check(StayInApp.onEmulator) { "a link opens the browser: guard the test with assumeEmulator(…)" }
        TheBrowser.forget()
        if (inReply) {
            val link = hasText(label, substring = true) and hasAnyAncestor(hasTestTag("chat.turn.reply"))
            waitUntil(20_000) { compose.onAllNodes(link).fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodes(link)[0].performClick(); compose.waitForIdle(); settle(600)
        } else tapLast(label)
        val opened = TheBrowser.opensAt(host)
        assertTrue("\"$label\" did not open the browser at $host; it shows: ${TheBrowser.shows().take(300)}", opened)
        TheBrowser.forget()
        ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)); settle(1_500)
    }
    /**
     * The id and stored title of the thread whose user asked [question]. 1.2.0 titles a chat from its first reply
     * (4689062c): the fake server's title is its paragraphs, so a chats-list row no longer
     * carries the question's words and is found by the title the store holds. Waits for the title request to land.
     */
    protected fun threadOf(question: String): Pair<String, String> {
        var found: Pair<String, String>? = null
        waitUntil(30_000) {
            found = runBlocking {
                val repo = ChatRepository(ChatDatabase.get(ctx).chatDao())
                repo.threads().first().firstNotNullOfOrNull { t ->
                    val title = t.title?.takeIf { it.isNotBlank() } ?: return@firstNotNullOfOrNull null
                    if (repo.messages(t.id).first().any { it.role == "user" && it.content.contains(question) }) t.id to title else null
                }
            }
            found != null
        }
        return found!!
    }
}
