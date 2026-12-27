package ai.teemoon.app

// The device smoke tour, run before every dev install while the UI iterates (the maintainer 2026-11-30: "Is there a general way to smoke
// test via simulator?"). Two tours, one light and one dark (2026-12-12: the per-theme tours cost ~45 min for one real catch
// in 30 days; iOS trims the same): each is teemoon at font 1.0, then the theme-specific guards in every other theme (below), then
// teemoon at font scale 2.0. A pass: the empty chat with the keyboard down
// and up (a theme's hero art, the coconut can's hidden theme art, shows and gives way), a new chat with the keyboard up and send
// above it, a reply and its generated title, the title bar clear of the status bar, then rename from the title, the chats list,
// settings → appearance → theme (switch and back), and the jump character's theme switch where the build has one. Every step is
// a screenshot — taken only while the e2e app is in front — that tools/smoke_contact_sheet.py lays out one sheet per theme.
//
// The theme-specific guards (themeGuards): the checks whose answer is a theme's own data, not the screen's. Each switches the
// app to that theme for the step (in place, through AppSettings, as the grid and the row do), in the tour's mode, and back
// after: the character's frame keyboard down vs up and its end gap (each theme's drawing and size), the composer edge's
// sharpness (each theme's ground: the dark dot grounds read lowest), the jump character's checks (each theme's seat, peek and
// art depth: teemoon's moonrise 0.45, shiba's ears part, the rest 0.22), and the where sheet's rendered contrast (each palette
// on the device's pixels; ThemeContrastTest holds every pair on the JVM). Everything else is theme-blind and runs once, in teemoon.
//
// Offline: the in-process FakeSseServer on 127.0.0.1 answers the turn and the title ("Lisbon Weekend Plan!"). App controls only:
// never system back or home (a system back once left the e2e app and put the owner's app in front, 2026-11-30).
// Run it with tools/smoke_tour.sh, which pulls the shots, builds the sheets and uninstalls the e2e app.

import android.content.Intent
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SmokeTourTest {
    @get:Rule(order = 0) val compose = emptyComposeRule()
    @get:Rule(order = 1) val pageSizeDialog = PageSizeDialogRule()
    private val ins get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = ins.targetContext
    private var scenario: ActivityScenario<MainActivity>? = null
    private var server: FakeSseServer? = null
    /**
     * The screens this run covers (workspace rule "touched screens only", 2026-12-07): `tools/smoke_tour.sh --screens chat,threads`
     * passes `-e screens chat,threads`. Names: chat (empty chat, reply, title bar, rename, jump character, sources sheet),
     * threads (the chats list and its filter), settings (the appearance theme grid; `theme` is the same group), where (the where
     * sheet), row (the jump character's theme row). Absent or "all": every step, as before. The steps that need a chat with a
     * reply (chat, row) share one prelude; the chats list's step through the renamed chat (5b) runs with chat.
     */
    private val screens: Set<String>? = InstrumentationRegistry.getArguments().getString("screens")
        ?.split(',')?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }?.toSet()?.takeIf { "all" !in it }
    private fun covers(vararg names: String) = screens == null || names.any { it in screens }
    /** The phone's own font scale, put back after the large-text pass whatever happens. */
    private var fontScaleWas: String? = null

    /** The first send asks for notifications, and the system's dialog takes the window (TitlesJourneyTest, 2026-11-30). */
    @Before fun grantNotifications() { ins.uiAutomation.grantRuntimePermission(ctx.packageName, android.Manifest.permission.POST_NOTIFICATIONS) }
    @After fun tearDown() {
        scenario?.close(); server?.close()
        runCatching { File(File(ctx.filesDir, UiTestSeeding.KEY_DIR), ".BRAVE_API_KEY").delete() }
        fontScaleWas?.let { shell("settings put system font_scale $it"); fontScaleWas = null }
    }

    // MARK: one tour per mode (2026-12-12; the per-theme tours, one test per theme, are gone)

    @Test fun light() = tour(AppAppearanceMode.LIGHT)
    @Test fun dark() = tour(AppAppearanceMode.DARK)

    /**
     * One mode's tour: teemoon at the phone's font scale with every other theme's guards, then teemoon at the largest text
     * (system font scale 2.0, put back after; the chat filter's menu and token at the largest text in both modes, 2026-12-01,
     * and the end rule held where the reply overflows). Both passes and every theme's guards run even when one fails, so the
     * sheets have every shot they can; the test fails at the end with each one's reason.
     */
    private fun tour(mode: AppAppearanceMode, theme: ThemeId = ThemeId.TEEMOON) {
        val failures = ArrayList<String>()
        for (fontScale in listOf(null, "2.0")) {
            if (fontScale != null) {
                fontScaleWas = shell("settings get system font_scale").trim().ifEmpty { "1.0" }
                shell("settings put system font_scale $fontScale")
            }
            val label = mode.stored + (fontScale?.let { "-fs$it" } ?: "")
            val started = System.currentTimeMillis()
            val before = failures.size
            try { pass(theme, mode, label, guardFailures = if (fontScale == null) failures else null) }
            catch (e: Throwable) {
                failures += "${theme.stored} $label: ${e.message?.lineSequence()?.firstOrNull()}"
                runCatching { log("${theme.stored} $label on screen: ${onScreen()}") }
                runCatching { shot(theme, label, "99-failed") }
            }
            finally { log("${theme.stored} $label ${if (failures.size > before) "FAILED" else "ok"} in ${(System.currentTimeMillis() - started) / 1000}s") }
            fontScaleWas?.let { shell("settings put system font_scale $it"); fontScaleWas = null }
        }
        assertTrue("${mode.stored}: ${failures.joinToString(" | ")}", failures.isEmpty())
    }

    /** [guardFailures] non-null: this pass also runs every other theme's guards (themeGuards), each failure added there. */
    private fun pass(theme: ThemeId, mode: AppAppearanceMode, label: String, guardFailures: MutableList<String>? = null) {
        // the reply is held after its first sentence and a few words (18 chunks): the mid-stream shot
        val s = FakeSseServer(delayMs = 4, lines = 3, titleReply = "Lisbon Weekend Plan!", pauseAfterChunks = 18)
        server?.close(); server = s
        launch(s, theme, mode)
        var n = 0
        fun step(name: String, contrastIn: String? = null, scrolls: String? = null) {
            n++
            // no popup over a sheet that is read, nor over the chat between them: a stray one is named here, at the step it is
            // first seen (a reply's "copy" menu sat over the where sheet and was read as its text, napCat light 4326ad3a)
            if (contrastIn != null || name in POPUP_FREE_STEPS) noStrayPopup(name)
            val bmp = shot(theme, label, "%02d-%s".format(n, name))
            // the rendered contrast of every text in the open sheet, on this screenshot (RenderedContrast, as the JVM sweep)
            if (contrastIn != null && scrolls != null) checkContrastScrolled(bmp, name, contrastIn, scrolls)
            else if (contrastIn != null) checkContrast(bmp, name, contrastIn)
        }

        // 0. the empty chat, keyboard down, then up with the composer still empty
        waitFor("the empty chat") { tagExists("chat.composer") }
        settle(700)
        // an empty chat focuses its composer on open: the keyboard down first, through the insets controller
        hideKeyboard(); waitFor("the keyboard down", 5_000) { !imeVisible() }; settle(700)
        val emptyDown = characterFrame(theme)
        if (covers("chat", "row")) {
        step("empty")
        tapComposer()
        waitFor("the keyboard", 5_000) { imeVisible() }
        settle(700)
        step("empty-ime-up")
        sameCharacterFrame("${theme.stored} $label empty chat, keyboard down vs up", emptyDown, characterFrame(theme))
        }

        // the steps 1-5b are a chat with a reply (chat, row): skipped when neither is selected
        if (covers("chat", "row")) {
        // 1. a new chat, the keyboard up with a short message in the composer
        compose.onAllNodes(hasTestTag("chat.composer"))[0].performTextInput("plan a long weekend in lisbon"); settle()
        waitFor("the keyboard", 5_000) { imeVisible() }
        settle(700)
        // 2. send is drawn, and wholly above the keyboard
        waitFor("the send control") { tagExists("chat.send") }
        // boundsInWindow is read live from the layout, so send and the keyboard's top are read together, and again until the
        // keyboard's slide and the composer's lift have landed: read once against a stale inset, nap cat dark on the Pixel
        // failed with "send (bottom 1467.0) is under the keyboard (top 1509)" — send's bottom re-read for the message after
        // it had risen (2026-12-02; its frame has send above the keyboard)
        fun sendAndKeyboardTop(): Pair<androidx.compose.ui.geometry.Rect, Int> {
            val b = node(hasTestTag("chat.send")).boundsInWindow
            val (windowH, imeBottom) = windowAndInset(WindowInsetsCompat.Type.ime())
            return b to windowH - imeBottom
        }
        runCatching { waitFor("send above the keyboard", 3_000) { sendAndKeyboardTop().let { (b, top) -> b.bottom <= top } } }
        val (sendBounds, keyboardTop) = sendAndKeyboardTop()
        check(sendBounds.height > 0f && sendBounds.width > 0f) { "send is not drawn: $sendBounds" }
        check(sendBounds.bottom <= keyboardTop) { "send (bottom ${sendBounds.bottom} px) is under the keyboard (top $keyboardTop px)" }
        step("ime-up")

        // 3. the reply, then the generated title in the header
        compose.onAllNodes(hasTestTag("chat.send"))[0].performClick()
        // mid-stream: is the reply themed while it streams? (the maintainer saw iPhone's coconut reply stream as plain text, 2026-11-30)
        waitFor("the stream to be held mid-reply", 30_000) { s.streamHeld && exists("Paragraph 1:") }
        hideKeyboard()
        val streaming = node(hasText("Paragraph 0:", substring = true))
        check(streaming.boundsInWindow.height > 0f) { "the streaming reply is not drawn" }
        check(tagExists("chat.stop")) { "the turn is not running at the mid-stream shot" }
        step("mid-stream")
        s.releaseStream()
        waitFor("the reply", 60_000) { exists("Paragraph 2:") }
        waitFor("the reply to end", 20_000) { !tagExists("chat.stop") }
        hideKeyboard()
        waitFor("the generated title in the header", 15_000) { headerShows("lisbon weekend plan") }
        step("reply-title")
        // 3b. in a chat too, the keyboard never changes the character's frame (the maintainer on 2959b997: "Character shrinks when
        // keyboard showing"; 2026-12-03), and the chat's frame is the empty chat's (2026-12-05, one size everywhere,
        // after the maintainer: "the moon icon (and perhaps others) is still oversized when the keyboard is showing")
        waitFor("the keyboard down", 5_000) { !imeVisible() }; settle(700)
        val chatDown = characterFrame(theme)
        sameCharacterFrame("${theme.stored} $label empty chat vs chat, keyboard down", emptyDown, chatDown)
        endGap(theme, "${theme.stored} $label chat, keyboard down")
        composerEdgeSharp(theme, label, "chat, keyboard down")
        val tapped = android.os.SystemClock.uptimeMillis()
        tapComposer()
        waitFor("the keyboard", 5_000) { imeVisible() }
        // still up 1 s after the tap (2026-12-05): on e9fb2c08 it showed and the app's own insets controller put it away
        // ~50 ms later, in a chat with a reply, light and dark, every theme on the Pixel (fix/120-ime-dark). Up once is not up.
        Thread.sleep((tapped + 1_000 - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0))
        check(imeVisible()) { "the keyboard went away within 1 s of tapping the composer in a chat with a reply" }
        settle(700)
        step("chat-ime-up")
        sameCharacterFrame("${theme.stored} $label chat, keyboard down vs up", chatDown, characterFrame(theme))
        endGap(theme, "${theme.stored} $label chat, keyboard up")
        composerEdgeSharp(theme, label, "chat, keyboard up")
        hideKeyboard(); waitFor("the keyboard down", 5_000) { !imeVisible() }

        // 4. the title bar: both controls there and clickable, nothing of it under the status bar
        val statusTop = windowAndInset(WindowInsetsCompat.Type.statusBars()).second.toFloat()
        val chats = node(hasContentDescription("chats")); val settings = node(hasContentDescription("settings")); val title = node(hasTestTag("chat.titleBlock"))
        for ((what, nd) in listOf("chats" to chats, "settings" to settings, "title" to title)) {
            check(nd.boundsInWindow.top >= statusTop) { "$what (top ${nd.boundsInWindow.top}) sits in the status bar (inset $statusTop)" }
        }
        check(chats.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick)) { "the chats control is not clickable" }
        check(settings.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick)) { "the settings control is not clickable" }

        // 5a. rename from the title's long-press
        // pressed until the menu is up (a long-press lost to the keyboard's last slide at the largest text, 2026-12-07: 20 s on
        // "the title menu" with the title on screen); the menu is looked for in both trees, as a user sees it
        fun renameItems() = compose.onAllNodes(hasText(TitleCopy.RENAME) and hasAnyAncestor(isPopup()), useUnmergedTree = true).fetchSemanticsNodes()
        tapUntil({ titleLongPress() }, "the title menu", landMs = LAND_MS) { renameItems().isNotEmpty() }
        step("title-menu")
        compose.onAllNodes(hasText(TitleCopy.RENAME) and hasAnyAncestor(isPopup()))[0].performClick(); settle()
        val field = hasSetTextAction() and hasAnyAncestor(hasTestTag("rename.field"))
        waitFor("the rename sheet") { tagExists("rename.sheet") && compose.onAllNodes(field).fetchSemanticsNodes().isNotEmpty() }
        settle(700)
        compose.onAllNodes(field)[0].performTextReplacement("smoke trip"); settle(300)
        step("rename-sheet", contrastIn = "rename.sheet")
        compose.onAllNodes(hasText(TitleCopy.SAVE) and hasAnyAncestor(hasTestTag("rename.sheet")))[0].performClick(); settle()
        waitFor("the rename sheet to close") { !tagExists("rename.sheet") }
        hideKeyboard()
        waitFor("the header to show the new name") { headerShows("smoke trip") }
        step("renamed")

        // 5b. the chats list shows the name; back through the row
        if (covers("chat")) {
        tapDescribed("chats")
        waitFor("the chats list") { tagExists("threads.list") }
        val row = hasAnyAncestor(hasTestTag("threads.list")) and hasText("smoke trip")
        waitFor("the row with the new name") { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        step("chats-list", contrastIn = "sheet")
        compose.onAllNodes(row)[0].performClick(); settle()
        waitFor("the chat again") { tagExists("chat.composer") && !tagExists("threads.list") }
        }
        }

        // 5c. settings → appearance: the theme grid first (2026-12-01); switch by a cell, look, switch back; out by the app's own controls
        val other = Themes.all.map { it.id }.let { all -> all[(all.indexOf(theme) + 1) % all.size] }
        if (covers("settings", "theme")) {
        // landed = the sheet's close control: re-tapping the gear under an opening sheet hits its scrim and closes it
        tapUntil("settings", "settings") { exists(A11yLabels.CLOSE_SETTINGS) }
        waitFor("settings' rows") { exists("appearance") }
        settle(500)
        // landed = appearance's theme grid (its first section): exists("mode") also matched settings' "developer mode"
        tapUntil({ tapText("appearance") }, "appearance") { tagExists("appearance.theme") }
        settle(500)
        waitFor("the theme grid's cells") { tagExists("theme.grid.${other.stored}") }
        checkThemeOrder("${theme.stored} $label appearance grid", gridThemes())
        step("theme-grid", contrastIn = "sheet")
        // the cells past the sheet's fold (two rows at font 1.0, all but the first at 2.0) are read too, scrolled into view
        compose.onAllNodes(hasTestTag("theme.grid.${Themes.all.last().id.stored}"))[0].performScrollTo(); settle(500)
        step("theme-grid-end", contrastIn = "sheet")
        // tapped until the theme has changed: a tap on a cell as the sheet is still scrolling or settling is lost, at the largest text most
        tapUntil({ tapTag("theme.grid.${other.stored}") }, "the switch to ${other.stored}", landMs = LAND_MS) { appTheme() == other }
        step("theme-switched")
        tapUntil({ tapTag("theme.grid.${theme.stored}") }, "the switch back to ${theme.stored}", landMs = LAND_MS) { appTheme() == theme }
        // appearance → settings, by the page's own back control. A tap during a page's slide can be lost (mono dark on the
        // Pixel, 2026-11-30, stayed on appearance), so each step taps until it has landed.
        tapUntil("back", "settings again") { exists(A11yLabels.CLOSE_SETTINGS) }
        // tapped until it has landed, each tap given 3 s: re-tapped every 800 ms as the sheet slid away, a tap aimed at the close
        // control's last place could reach the chat under it, where the reply is (its long-press is the "copy" menu)
        tapUntil(A11yLabels.CLOSE_SETTINGS, "the chat, settings closed") { tagExists("chat.composer") && !exists(A11yLabels.CLOSE_SETTINGS) }
        step("back-in-chat")
        }

        // 5c'. the where sheet from the composer's chip: its text read on the device's pixels; out by its close control
        if (covers("where")) {
        tapTag("chat.whereChip")
        waitFor("the where sheet") { tagExists("sheet") && compose.onAllNodes(hasContentDescription("close")).fetchSemanticsNodes().isNotEmpty() }
        settle(700)
        step("where-sheet", contrastIn = "sheet")
        tapUntil("close", "the chat, where closed") { tagExists("chat.composer") && !tagExists("sheet") }
        }

        // 5c''. the jump character, at rest and (where the chat is long enough) scrolled up — where the build has it
        if (!covers("chat")) log("${theme.stored} $label jump character checks: chat is not selected, skipped")
        else if (tagExists("chat.jumpCharacter")) jumpCharacterChecks(theme, label)
        else log("${theme.stored} $label jump character checks: no chat.jumpCharacter in this build, skipped")

        // 5c'''. the theme-specific guards in every other theme, switched to for the step and back (2026-12-12)
        if (guardFailures != null && covers("chat", "where")) {
            for (t in Themes.all.map { it.id }.filter { it != theme }) themeGuards(t, label, guardFailures)
            switchTheme(theme)
        }

        // 5d. the jump character's theme row (ThemeRow.kt, the maintainer's pick 2026-12-03): long-press it, slide along the row to a
        // slot, lift (kept); then open it, read the seven in order, slide away and back to the start, lift (nothing changes)
        if (!covers("row")) log("${theme.stored} $label theme row: row is not selected, skipped")
        else if (tagExists("chat.jumpCharacter")) {
            val all = Themes.all
            val before = appTheme()
            val start = all.indexOfFirst { it.id == before }.coerceAtLeast(0)
            val pick = (start + 3) % all.size
            /** Slot [i]'s centre on the composer panel, in the target's own coordinates, at the press's height. */
            fun aim(i: Int): Offset {
                val panel = node(hasTestTag("chat.panel")).boundsInRoot
                val t = compose.onAllNodes(hasTestTag("chat.jumpCharacter"))[0].fetchSemanticsNode()
                return Offset(ThemeRowGeometry.slotCentre(i, panel.left, panel.width, all.size) - t.positionInRoot.x, t.size.height / 2f)
            }
            fun row(slot: Int, cancel: Boolean) {
                val to = aim(slot); val back = aim(start)
                compose.onAllNodes(hasTestTag("chat.jumpCharacter"))[0].performTouchInput {
                    down(center); advanceEventTime(ThemeRowMotion.HOLD_MS + 1_200L)
                    moveTo(to); advanceEventTime(250)
                    if (cancel) { moveTo(back); advanceEventTime(150) }
                    up()
                }
            }
            row(pick, cancel = false)
            settle(2_400)
            step("theme-row-pick")
            log("${theme.stored} $label theme row: ${before?.stored} -> ${appTheme()?.stored}")
            check(appTheme() == all[pick].id) { "the row's slide to ${all[pick].id.stored} saved ${appTheme()?.stored}" }
            // the cancel gesture in two halves, so the open row's slots are read between them; the finger always lifts
            val now = all.indexOfFirst { it.id == appTheme() }.coerceAtLeast(0)
            val held = compose.onAllNodes(hasTestTag("chat.jumpCharacter"))[0]
            val away = aim((now + 2) % all.size)
            held.performTouchInput { down(center); advanceEventTime(ThemeRowMotion.HOLD_MS + 1_200L); moveTo(away); advanceEventTime(250) }
            try { Thread.sleep(900); checkThemeOrder("${theme.stored} $label theme row", rowThemes()) }
            finally { val back = aim(now); held.performTouchInput { moveTo(back); advanceEventTime(150); up() } }
            settle(2_400)
            step("theme-row-cancel")
            check(appTheme() == all[pick].id) { "a lift on the start changed the theme to ${appTheme()?.stored}" }
            // the same under Reduce Motion (fades only): on an emulator only, never a setting on a person's phone;
            // the app reads the setting when its window is made, so the activity is recreated around it
            if (android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk_gphone")) {
                val was = shell("settings get global animator_duration_scale").trim().ifEmpty { "1" }
                try {
                    shell("settings put global animator_duration_scale 0")
                    scenario!!.recreate(); settle(2_000)
                    waitFor("the chat after the recreate") { tagExists("chat.jumpCharacter") }
                    row(start, cancel = false)
                    settle(800)
                    step("theme-row-reduce-motion")
                    check(appTheme() == all[start].id) { "under Reduce Motion the row's slide saved ${appTheme()?.stored}" }
                } finally { shell("settings put global animator_duration_scale ${if (was == "null") "1" else was}"); scenario!!.recreate(); settle(1_500) }
            } else log("${theme.stored} $label theme row under Reduce Motion: a phone, not an emulator; skipped (no system setting is changed on a phone)")
        } else log("${theme.stored} $label jump character: no chat.jumpCharacter in this build, step skipped")

        // 6. the sources sheet (2026-11-30: the coconut dark sources sheet's text was near-invisible on a test phone): a
        // grounded turn against the fake's own search (one source), the "1 source" chip under the reply, the sheet it opens
        val g = FakeSseServer(delayMs = 4, lines = 3, toolRound = true, titleReply = "Lisbon Weekend Plan!")
        server?.close(); server = g
        if (covers("chat")) {
        // grounding is keyed from the seed's key file (UiTestSeeding: no file, no key, and the turn gets the "turn on web search"
        // offer instead of sources — every dark pass on the Pixel, 2026-12-01); the fake endpoint never checks the key
        File(ctx.filesDir, UiTestSeeding.KEY_DIR).apply { mkdirs() }.let { File(it, ".BRAVE_API_KEY").writeText("uitest-brave-key") }
        launch(g, theme, mode, UiTestSeeding.EXTRA_GROUNDING to true, UiTestSeeding.EXTRA_BRAVE_ENDPOINT to "${g.baseUrl}/llm/context")
        compose.onAllNodes(hasTestTag("chat.composer"))[0].performTextInput("what is on in lisbon this weekend?"); settle()
        // send until the turn has started: a tap as the keyboard lifts the composer can land where send was (axolotl light on
        // the Pixel, 2026-12-02: the question stayed in the composer and no turn ran); stop or the chip means it was sent
        tapUntil({ compose.onAllNodes(hasTestTag("chat.send"))[0].performClick(); settle() }, "the grounded turn to start") {
            tagExists("chat.stop") || tagExists("chat.sourcesChip") }
        waitFor("the reply and its sources chip", 60_000) { tagExists("chat.sourcesChip") && !tagExists("chat.stop") }
        hideKeyboard()
        tapTag("chat.sourcesChip")
        waitFor("the sources sheet") { tagExists("chat.sourcesSheet") }
        settle(700)
        step("sources-sheet", contrastIn = "chat.sourcesSheet")
        tapUntil("close", "the chat, sources closed") { !tagExists("chat.sourcesSheet") }
        }

        // 7. the chats list's filter (1.2.0, the maintainer's pick B, 2026-12-01): a seeded near.ai incident that ended yesterday and five chats,
        // three sealed inside it (seed_incident). The filter button beside "+", its menu, the token in search; the token clears it.
        if (!covers("threads")) return
        launch(g, theme, mode, UiTestSeeding.EXTRA_INCIDENT to true)
        // a tap just after the launch can be lost (shiba dark on the Pixel, 2026-12-02, stayed on the chat): tap until it lands
        tapUntil("chats", "the chats list") { tagExists("threads.list") }
        waitFor("the seeded chats and the filter button") { tagExists("threads.filterButton") && exists("packing list for lisbon") }
        step("chats-filter-button", contrastIn = "sheet", scrolls = "threads.list")
        // each row's badge, read row by row with the row scrolled into view: the list is lazy, and the three marked chats
        // (sealed two days ago) sort under the two of today, past the half-open sheet's fold, so a count of the composed
        // badges found none of them on the Pixel (2026-12-02, every pass that reached this step)
        for ((title, marked) in listOf("what is a trusted execution environment?" to true, "summarise the lease agreement" to true,
            "symptoms of iron deficiency" to true, "packing list for lisbon" to false, "rewrite my cover letter" to false)) {
            compose.onAllNodes(hasTestTag("threads.list"))[0].performScrollToNode(hasText(title)); settle(300)
            // the row and the badges in one read, by their laid-out boxes (boundsInRoot is clipped: a badge cut by the sheet's
            // edge moves its centre), read again while they disagree: the half-open sheet can still be rising after the scroll,
            // so a row's box and a neighbour's badge from two moments matched (shiba dark, e44fd813 on the Pixel, 2026-12-03:
            // "rewrite my cover letter" read as badged; its shot has no badge on it). A real badge stays on every read.
            fun laid(n: SemanticsNode) = Rect(n.positionInRoot, n.size.toSize())
            fun badgedNow(): Boolean {
                val rowBox = laid(node(hasAnyAncestor(hasTestTag("threads.list")) and hasText(title)))
                return compose.onAllNodes(hasTestTag("threads.exposedBadge"), useUnmergedTree = true).fetchSemanticsNodes()
                    .any { rowBox.contains(laid(it).center) }
            }
            var badged = badgedNow()
            repeat(3) { if (badged != marked) { settle(400); badged = badgedNow() } }
            check(badged == marked) { if (marked) "the marked chat \"$title\" does not carry its badge" else "the unmarked chat \"$title\" carries a badge" }
        }
        compose.onAllNodes(hasTestTag("threads.list"))[0].performScrollToIndex(0); settle(300)
        // tapped only while the button is there, and given time to land: a second tap on a popup still opening closes it, and the
        // retry then waited 20 s for a button the open menu had covered (largest text, dark, 2026-12-07)
        tapUntil({ if (tagExists("threads.filterButton") && !tagExists("threads.filterMenu.exposed")) tapTag("threads.filterButton") },
            "the filter menu", landMs = LAND_MS) { tagExists("threads.filterMenu.exposed") }
        settle(400)
        step("chats-filter-menu")
        tapUntil({ if (tagExists("threads.filterMenu.exposed")) tapTag("threads.filterMenu.exposed") }, "the filter to apply", landMs = LAND_MS) { tagExists("threads.filterToken") }
        // a row in the list, never the chat behind the sheet: the seeded launch opens on the newest chat, "packing list for lisbon"
        // (an unscoped exists() saw its title and never let the filter land, the Pixel 2026-12-02)
        fun listed(title: String) = compose.onAllNodes(hasAnyAncestor(hasTestTag("threads.list")) and hasText(title)).fetchSemanticsNodes().isNotEmpty()
        waitFor("the token in search, the list filtered") { tagExists("threads.filterToken") && !listed("packing list for lisbon") }
        step("chats-filter-token", contrastIn = "sheet", scrolls = "threads.list")
        tapUntil({ if (tagExists("threads.filterToken")) tapTag("threads.filterToken") }, "the token to clear", landMs = LAND_MS) { !tagExists("threads.filterToken") }
        // the list is lazy: at the largest text the half-open sheet shows too few rows for "packing list for lisbon", which sorts
        // under the three sealed ones, so it is scrolled to before it is looked for, as a user would
        waitFor("the token gone, the whole list back") {
            !tagExists("threads.filterToken") &&
                (listed("packing list for lisbon") || run { compose.onAllNodes(hasTestTag("threads.list"))[0].performScrollToNode(hasText("packing list for lisbon")); compose.waitForIdle(); listed("packing list for lisbon") })
        }
        tapUntil("close", "the chat, the list closed") { tagExists("chat.composer") && !tagExists("threads.list") }
    }

    /**
     * The jump character on the device (the maintainer 2026-12-01): "i dont think they should animate when its already at the bottom",
     * "there's also a chevron visible on the android next to the character that shouldnt be there", "some of the character
     * like the moon are covered by the composer"; then (2026-12-02 via review) "Original idle everywhere" + "Keep the original face".
     * At the bottom: the first version's idle is on (Reduce Motion: off, and the bob holds 0), no beckon, the pose at rest, the
     * drawing the theme's own (an auto-advancing test clock freezes infinite animations, so the idle flag is read, not the
     * bob's values; the JVM motion check steps them); no chevron
     * (no badge cue on the art, no chevron or badge node, no plain jump button beside it); drawn whole (nothing clips it), seated by
     * its theme (a stander on the edge, in front; a peeker part-hidden behind the composer), clear of send and the chips. Scrolled to
     * the top: it beckons (MOVING, motion only, or Reduce Motion's STILL cue) when the jump is offered, its drawing unchanged; a
     * tap takes the jump and the beckon is gone again (the idle stays). A chat too short to offer the jump says so in the log.
     */
    /** The hero art's figure meets neither the "teemoon" hero nor the jump character's drawing or target (as drawn, unclipped). */
    /**
     * The character's per-frame pose and bob are in semantics only while [MotionReadout] is on (the app never turns it on:
     * per frame it was recomposition and accessibility work, fix/120-idle-per-frame). On for these readers only, so the
     * row and the grid after them run as the app does.
     */
    private fun jumpCharacterChecks(theme: ThemeId, label: String) {
        ins.runOnMainSync { MotionReadout.on = true }; settle(300)
        try { jumpCharacterReads(theme, label) } finally { ins.runOnMainSync { MotionReadout.on = false }; settle(300) }
    }

    /** The opaque rows (alpha ≥ 0.5) of [res] (and [part]) drawn Fit in a square, as fractions of its height: (top, bottom). */
    private fun artRows(vararg res: Int): Pair<Float, Float> = res.filter { it != 0 }.map { r ->
        val n = 500
        val dr = androidx.core.content.ContextCompat.getDrawable(ctx, r)!!
        val s = minOf(n / dr.intrinsicWidth.toFloat(), n / dr.intrinsicHeight.toFloat())
        val dw = (dr.intrinsicWidth * s).toInt(); val dh = (dr.intrinsicHeight * s).toInt(); val x0 = (n - dw) / 2; val y0 = (n - dh) / 2
        val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        dr.setBounds(x0, y0, x0 + dw, y0 + dh); dr.draw(android.graphics.Canvas(bmp))
        val px = IntArray(n * n); bmp.getPixels(px, 0, n, 0, 0, n, n); bmp.recycle()
        fun opaque(y: Int) = (0 until n).any { x -> (px[y * n + x] ushr 24) >= 128 }
        (0 until n).first { opaque(it) } / n.toFloat() to ((n - 1 downTo 0).first { opaque(it) } + 1) / n.toFloat()
    }.reduce { a, b -> minOf(a.first, b.first) to maxOf(a.second, b.second) }

    /**
     * The lowest laid-out turn (a reply or a user bubble) is above the composer's top edge and clear of the character's drawn
     * part: its box above the edge, lifted by the idle's top (2 × BOB). Read from the UI at [where].
     */
    private fun lastBubbleClear(where: String, art: () -> SemanticsNode?) {
        val a = art() ?: error("$where: no character drawing")
        val d = ctx.resources.displayMetrics.density
        val edge = (compose.onAllNodes(hasTestTag("chat.panel"), useUnmergedTree = true).fetchSemanticsNodes()).first().boundsInRoot.top
        val c = a.layoutInfo.coordinates
        val whole = androidx.compose.ui.geometry.Rect(c.positionInRoot(), c.size.toSize())
        val drawn = androidx.compose.ui.geometry.Rect(whole.left, whole.top - 2 * MascotMotion.BOB.value * d, whole.right, minOf(whole.bottom, edge))
        val nodes = compose.onAllNodes(hasTestTag("chat.turn.reply"), useUnmergedTree = true).fetchSemanticsNodes() + compose.onAllNodes(hasTestTag("chat.turn.user"), useUnmergedTree = true).fetchSemanticsNodes()
        val list = compose.onAllNodes(hasTestTag("chat.transcript"), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
        // placed rows inside the transcript's visible box only: a row measured ahead but not placed reads as the whole list (LowestTurn)
        var low: androidx.compose.ui.geometry.Rect? = null
        ins.runOnMainSync { low = LowestTurn.of(nodes.map { LowestTurn.Read(it.boundsInRoot, it.layoutInfo.isPlaced) }, list?.boundsInRoot) }
        val last = low
        if (last == null) { log("$where: no turn laid out; the last-bubble check is skipped"); return }
        check(last.bottom <= edge + 0.6f * d) { "$where: the last bubble $last reaches under the composer's top edge ($edge px)" }
        check(!last.overlaps(drawn)) { "$where: the last bubble $last is under the character's drawing $drawn (density $d)" }
    }

    /** Waits (up to 3 s) until the composer's top edge reads the same on the main thread twice in a row, 100 ms (several frames) apart. */
    private fun settledEdge(panel: SemanticsNode, where: String) {
        var prev = Float.NaN
        repeat(30) {
            var e = 0f; ins.runOnMainSync { e = panel.boundsInRoot.top }
            if (e == prev) return
            prev = e; Thread.sleep(100)
        }
        log("$where: the composer's edge never settled (last $prev px); reading anyway")
    }

    private fun jumpCharacterReads(theme: ThemeId, label: String) {
        fun art() = (compose.onAllNodes(hasTestTag("chat.jumpCharacter.art"), useUnmergedTree = true).fetchSemanticsNodes() +
            compose.onAllNodes(hasTestTag("theme.mascot"), useUnmergedTree = true).fetchSemanticsNodes()).firstOrNull()
        val a = art() ?: error("${theme.stored} $label: chat.jumpCharacter with no drawing")
        check(a.config.getOrNull(JumpCharacterBeckon) == JumpBeckon.NONE) { "at the bottom the character beckons: ${a.config.getOrNull(JumpCharacterBeckon)}" }
        val reduce = android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        val character = Themes.of(theme).character
        check(a.config.getOrNull(JumpCharacterIdle) == !reduce) { "at the bottom the idle is ${a.config.getOrNull(JumpCharacterIdle)} (Reduce Motion $reduce)" }
        val bobs = HashSet<Float>(); val faces = HashSet<Int?>()
        repeat(12) { art()?.config?.let { c -> c.getOrNull(JumpCharacterBob)?.let { bobs += it }; faces += c.getOrNull(ThemeArtRes)
            check(c.getOrNull(JumpCharacterPose)?.moves != true) { "at the bottom the character leaves its rest pose: ${c.getOrNull(JumpCharacterPose)}" } }; Thread.sleep(100) }
        if (reduce) check(bobs == setOf(0f)) { "under Reduce Motion the character idles (bob $bobs)" }
        check(bobs.all { it <= 0.001f && it >= -2f * MascotMotion.BOB.value - 0.001f }) { "the idle bob leaves its seat (bob $bobs)" }
        check(faces == setOf(character?.drawable)) { "the character's drawing is not its own at the bottom: $faces" }
        check(a.config.none { it.key.name == "JumpCharacterCue" }) { "the character still carries the badge cue" }
        val tags = compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
        val chevrons = tags.filter { (it.contains("chevron", true) && it != "title.chevron") || (it.contains("badge", true) && !it.startsWith("threads.")) }
        check(chevrons.isEmpty()) { "a chevron by the character: $chevrons" }
        check("chat.jumpToLatest" !in tags) { "the plain jump button (its chevron) beside the character" }
        // drawn whole, in front, on the edge, clear of the controls
        val panel = (compose.onAllNodes(hasTestTag("chat.panel"), useUnmergedTree = true).fetchSemanticsNodes()).first()
        val d = ctx.resources.displayMetrics.density
        // Read once the inset has settled, and in ONE main-thread pass: two reads on the test thread while the inset still
        // animated put the drawing 172 px off its seat (axolotl dark) though every frame showed it seated.
        settledEdge(panel, "${theme.stored} $label")
        lateinit var whole: Rect; lateinit var shown: Rect; var edge = 0f
        ins.runOnMainSync {
            val c = a.layoutInfo.coordinates
            whole = Rect(c.positionInRoot(), c.size.toSize()); shown = a.boundsInRoot; edge = panel.boundsInRoot.top
        }
        check(kotlin.math.abs(whole.top - shown.top) < 1f && kotlin.math.abs(whole.bottom - shown.bottom) < 1f && kotlin.math.abs(whole.left - shown.left) < 1f && kotlin.math.abs(whole.right - shown.right) < 1f) { "the character is clipped: $shown of $whole" }
        // The seat is theme data (164484bc, the maintainer's pick 2026-12-01: "animals PEEK, objects stand WHOLE"). A stander's foot is on
        // the edge and it draws in front of the composer; a peeker shows JumpCharacterGeometry.fraction of it above the edge, its
        // foot the rest of its height below, drawn BEFORE (behind) the opaque composer, which covers that part.
        val seat = Themes.of(theme).character?.seat ?: CharacterSeat.STAND
        val hiddenH = whole.height * (1f - (character?.let { JumpCharacterGeometry.fraction(it) } ?: 1f))
        check(kotlin.math.abs(whole.bottom - hiddenH - edge) <= 0.6f * d) {
            "the ${seat.name.lowercase()} character's foot is ${(whole.bottom - edge) / d} dp below the composer's top edge (its seat puts it at ${hiddenH / d} dp)" }
        if (seat == CharacterSeat.STAND) check(drawsAfter(a, panel)) { "the standing character is drawn before (behind) the composer" }
        else {
            check(drawsAfter(panel, a)) { "the peeking character is drawn after (in front of) the composer" }
            // its hidden part only under the composer: inside the panel's box, never past its sides or its foot
            val p = panel.boundsInRoot
            check(whole.left >= p.left - 1f && whole.right <= p.right + 1f && whole.bottom <= p.bottom + 1f) { "the peeker's hidden part (${whole.left}, $edge, ${whole.right}, ${whole.bottom}) is not wholly under the composer $p" }
            // the depth is the ART's (the maintainer 2026-12-03 via review: "without paws but still behind composer", the first mochi's
            // depth): 0.22 ± 0.02 of the drawing's opaque art below the edge, its bounds rastered from the drawable (and its
            // part) as Image draws it, Fit in the square box; motion/PeekDepthTest holds the same on the JVM
            val (artT, artB) = artRows(character!!.drawable, character.part)
            val artTop = whole.top + artT * whole.height; val artBottom = whole.top + artB * whole.height
            val hidden = (artBottom - edge) / (artBottom - artTop)
            // teemoon's full moon rises deeper, a moonrise (the maintainer 2026-12-03 via review, "ok lets do b3"): 0.45 ± 0.03
            val (want, tol) = if (theme == ThemeId.TEEMOON) 0.45f to 0.03f else 0.22f to 0.02f
            check(kotlin.math.abs(hidden - want) <= tol) { "the peeker hides ${"%.3f".format(hidden)} of its art below the composer's top edge (wants $want ± $tol)" }
        }
        // the part a person sees: above the edge (all of a stander)
        val visible = androidx.compose.ui.geometry.Rect(whole.left, whole.top, whole.right, minOf(whole.bottom, edge))
        check(visible.height > 0f) { "nothing of the character shows above the composer: $whole, edge $edge" }
        val target = node(hasTestTag("chat.jumpCharacter")).boundsInRoot
        check(target.width >= 48f * d - 1f && target.height >= 48f * d - 1f) { "the character's target is under 48 dp: ${target.width / d} x ${target.height / d} dp" }
        check(target.left <= visible.left + 1f && target.right >= visible.right - 1f && target.top <= visible.top + 1f && target.bottom >= visible.bottom - 1f) { "the target $target does not cover the visible character $visible" }
        check(target.bottom <= edge + 0.6f * d) { "the target reaches ${(target.bottom - edge) / d} dp under the composer's top edge" }
        // each fetch is its own snapshot: on a hit the composer's top and the target are read again, so a composer that moved
        // between the reads (an inset still settling) is named as that, and a real overlap carries its numbers
        for (tag in listOf("chat.send", "chat.stop", "chat.attach", "chat.whereChip", "chat.webChip")) for (n in compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()) {
            val r = n.boundsInRoot
            if (!r.overlaps(visible) && !r.overlaps(target)) continue
            val edgeNow = (compose.onAllNodes(hasTestTag("chat.panel"), useUnmergedTree = true).fetchSemanticsNodes()).first().boundsInRoot.top
            val targetNow = node(hasTestTag("chat.jumpCharacter")).boundsInRoot
            check(kotlin.math.abs(edgeNow - edge) < 1f && targetNow == target) { "the composer moved while the character was read (edge ${edge / d} → ${edgeNow / d} dp, target $target → $targetNow, $tag $r)" }
            error("the character over $tag: $tag $r px, the target $target, the visible drawing $visible, the composer's top edge $edge, density $d")
        }
        // the last bubble clear of the character (the maintainer 2026-12-03, the review's call: the last reply slid under the character with the
        // keyboard up): at rest at the chat's end, and with the keyboard up; motion/LastBubbleClearTest holds it on the JVM
        lastBubbleClear("${theme.stored} $label at rest") { art() }
        tapComposer()
        waitFor("the keyboard", 5_000) { imeVisible() }; settle(900)
        lastBubbleClear("${theme.stored} $label keyboard up") { art() }
        hideKeyboard(); waitFor("the keyboard down", 5_000) { !imeVisible() }; settle(700)
        // scrolled to the top: the beckon, where the jump is offered
        compose.onAllNodes(hasTestTag("chat.transcript"))[0].performScrollToIndex(0); settle(800)
        val offered = node(hasTestTag("chat.jumpCharacter")).config.getOrNull(SemanticsProperties.ContentDescription)?.contains(JUMP_TO_LATEST_LABEL) == true
        if (!offered) { log("${theme.stored} $label jump character: the chat is too short to offer the jump; the scrolled-up beckon is not checked"); return }
        val up = art()?.config?.getOrNull(JumpCharacterBeckon)
        check(up == (if (reduce) JumpBeckon.STILL else JumpBeckon.MOVING)) { "scrolled up, the character does not beckon: $up (Reduce Motion $reduce)" }
        val rest = character?.reaction?.let { JumpReactions.rest(it) }
        repeat(12) { art()?.config?.let { c ->
            check(c.getOrNull(ThemeArtRes) == character?.drawable) { "scrolled up, the character's drawing changes: ${c.getOrNull(ThemeArtRes)}" }
            val q = c.getOrNull(JumpCharacterPose)
            if (!reduce && q != null && rest != null) check(q.copy(dy = rest.dy) == rest && q.dy <= 0f) { "the beckon is more than motion: $q" }
            check(c.getOrNull(JumpCharacterIdle) == !reduce) { "scrolled up the idle is ${c.getOrNull(JumpCharacterIdle)}" } }; Thread.sleep(100) }
        compose.onAllNodes(hasTestTag("chat.jumpCharacter"))[0].performClick(); settle(1_200)
        check(art()?.config?.getOrNull(JumpCharacterBeckon) == JumpBeckon.NONE) { "after the jump the character still beckons" }
        check(art()?.config?.getOrNull(JumpCharacterIdle) == !reduce) { "after the jump the idle is ${art()?.config?.getOrNull(JumpCharacterIdle)}" }
        log("${theme.stored} $label jump character: idle ${!reduce} at the bottom, $up scrolled up (own face), no beckon after the jump; whole, in front, no chevron")
    }

    /**
     * The guards whose answer is [t]'s own data (the file's head lists them), in the tour's chat with a reply: the app switched to
     * [t] in place, in the tour's mode. Shots go to [t]'s own sheet under [label]. A failure is added to [failures] with [t]'s
     * name, its frame kept as 99-failed, and the chat brought back (keyboard down, sheet closed) for the next theme.
     */
    private fun themeGuards(t: ThemeId, label: String, failures: MutableList<String>) {
        val started = System.currentTimeMillis()
        var k = 0
        fun step(name: String, contrastIn: String? = null) {
            k++
            if (contrastIn != null) noStrayPopup(name)
            val bmp = shot(t, label, "%02d-guard-%s".format(k, name))
            if (contrastIn != null) checkContrast(bmp, "${t.stored} $name", contrastIn)
        }
        try {
            switchTheme(t)
            if (covers("chat")) {
                hideKeyboard(); waitFor("the keyboard down", 5_000) { !imeVisible() }; settle(700)
                val down = characterFrame(t)
                step("chat")
                endGap(t, "${t.stored} $label chat, keyboard down")
                composerEdgeSharp(t, label, "chat, keyboard down")
                tapComposer()
                waitFor("the keyboard", 5_000) { imeVisible() }; settle(700)
                step("chat-ime-up")
                sameCharacterFrame("${t.stored} $label chat, keyboard down vs up", down, characterFrame(t))
                hideKeyboard(); waitFor("the keyboard down", 5_000) { !imeVisible() }; settle(700)
                if (tagExists("chat.jumpCharacter")) jumpCharacterChecks(t, label)
                else log("${t.stored} $label jump character: no chat.jumpCharacter in this build, skipped")
            }
            if (covers("where")) {
                tapTag("chat.whereChip")
                waitFor("the where sheet") { tagExists("sheet") && compose.onAllNodes(hasContentDescription("close")).fetchSemanticsNodes().isNotEmpty() }
                settle(700)
                step("where-sheet", contrastIn = "sheet")
                tapUntil("close", "the chat, where closed") { tagExists("chat.composer") && !tagExists("sheet") }
            }
            log("${t.stored} $label guards ok in ${(System.currentTimeMillis() - started) / 1000}s")
        } catch (e: Throwable) {
            failures += "${t.stored} $label guards: ${e.message?.lineSequence()?.firstOrNull()}"
            log("${t.stored} $label guards FAILED in ${(System.currentTimeMillis() - started) / 1000}s")
            runCatching { log("${t.stored} $label on screen: ${onScreen()}") }
            runCatching { shot(t, label, "99-failed") }
            runCatching { ins.runOnMainSync { MotionReadout.on = false }; hideKeyboard() }
            runCatching { if (tagExists("sheet")) tapUntil("close", "the chat, where closed") { !tagExists("sheet") } }
        }
    }

    /** The app's theme set in place (the tour's mode kept), as the grid and the row set it, and the chat drawn in it. */
    private fun switchTheme(t: ThemeId) {
        ins.runOnMainSync { app.state!!.settings.appTheme = t }
        settle(1_000)
        check(appTheme() == t) { "the switch to ${t.stored} did not take: ${appTheme()?.stored}" }
        waitFor("the chat drawn in ${t.stored}") { tagExists("chat.composer") }
    }

    /** Steps with no popup expected but the sheets read for contrast: the chat between the sheets. */
    private val POPUP_FREE_STEPS = setOf("renamed", "back-in-chat")

    /** Every open popup (a menu's own window): its box on screen and its texts, read in the unmerged tree. */
    private fun openPopups(): List<Pair<ScreenBox, List<String>>> =
        compose.onAllNodes(isPopup(), useUnmergedTree = true).fetchSemanticsNodes().map { p ->
            val at = p.positionOnScreen
            val texts = ArrayList<String>().also { acc ->
                fun walk(n: SemanticsNode) { n.config.getOrElseNullable(SemanticsProperties.Text) { null }?.forEach { acc += it.text }; n.children.forEach(::walk) }
                walk(p) }
            ScreenBox(at.x.toInt(), at.y.toInt(), (at.x + p.size.width).toInt(), (at.y + p.size.height).toInt()) to texts
        }

    /**
     * Fails when a popup is open over [step]: "a popup is open over <step>: <its text>". A menu still closing is given 2 s to
     * go. Never dismissed here (no system back: the tour leaves only through the app's controls).
     */
    private fun noStrayPopup(step: String) {
        runCatching { waitFor("no popup over $step", 2_000) { openPopups().isEmpty() } }
        WindowCover.strayPopup(step, openPopups().map { it.second })?.let { error(it) }
    }

    /**
     * One long-press on the title pill, at its own centre (its node found by tag, read after idle): no scroll first (the
     * title is in the fixed bar; a scroll moved only the transcript). A press that opened any popup but the title's menu
     * landed off the title, and fails naming it rather than being pressed again over whatever it opened.
     */
    private fun titleLongPress() {
        fun others() = openPopups().map { it.second }.filter { TitleCopy.RENAME !in it }
        WindowCover.strayPopup("the title long-press", others())?.let { error("$it (open before the press)") }
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("chat.titleBlock"))[0].performTouchInput { longClick(center) }
        settle()
        WindowCover.strayPopup("the title long-press", others())?.let { error("$it (the press landed off the title)") }
    }

    /** Whether [a] draws after [b]: at their nearest common ancestor, [a]'s branch comes later. */
    private fun drawsAfter(a: SemanticsNode, b: SemanticsNode): Boolean {
        fun path(n: SemanticsNode) = generateSequence(n) { it.parent }.toList().reversed()
        val pa = path(a); val pb = path(b)
        var i = 0
        while (i < pa.size && i < pb.size && pa[i].id == pb[i].id) i++
        if (i == 0 || i >= pa.size || i >= pb.size) return false
        val kids = pa[i - 1].children.map { it.id }
        return kids.indexOf(pa[i].id) > kids.indexOf(pb[i].id)
    }

    /**
     * Every text under [scopeTag] read on [screen]'s pixels (RenderedContrast, the JVM sweep's measure): the glyph against
     * the colour really behind it, 4.5:1 for text, 3:1 for WCAG's large text. Fails the pass naming each text under its floor.
     * With [scrolls] (the tag of the sheet's list) the texts behind the sheet's pinned header or footer are returned, not read.
     */
    private fun checkContrast(screen: Bitmap, step: String, scopeTag: String, scrolls: String? = null): ContrastRead {
        val bmp = if (screen.config == Bitmap.Config.ARGB_8888) screen else screen.copy(Bitmap.Config.ARGB_8888, false)
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h).also { bmp.getPixels(it, 0, w, 0, 0, w, h) }
        val density = ctx.resources.displayMetrics.density
        val tops = compose.onAllNodes(hasTestTag(scopeTag), useUnmergedTree = true).fetchSemanticsNodes()
        // The theme grid's miniature chats (ThemeGridGeometry.MINI_TAG) are not read: each is a picture of a theme, WCAG 1.4.3's
        // "incidental" text in a picture, hidden from TalkBack (clearAndSetSemantics, one label per cell). Their "ask anything"
        // is drawn at a fraction of its size on the card's own ground and read 2.30-3.07:1 here (axolotl, mochi). Every other
        // text, the live composer's placeholder included, is held to the floor unchanged.
        val texts = ArrayList<SemanticsNode>().also { acc ->
            fun walk(n: SemanticsNode) { acc += n; if (n.config.getOrNull(SemanticsProperties.TestTag) != ThemeGridGeometry.MINI_TAG) n.children.forEach(::walk) }
            tops.forEach(::walk) }
            .filter { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }?.joinToString()?.isNotBlank() == true }
        // the boxes of every other window over the sheet (the app's popups): a text under one is not on screen to read, and its
        // pixels are the cover's, ink and ground alike (1.00:1, napCat light 4326ad3a); named as covered, never measured
        val popups = openPopups()
        val covered = ArrayList<String>()
        val (bands, inBands) = if (scrolls != null) pinnedBands(scrolls, density) else emptyList<ScreenBox>() to emptySet<Int>()
        val behind = LinkedHashSet<String>(); val read = LinkedHashSet<String>()
        fun words(n: SemanticsNode) = n.config.getOrElseNullable(SemanticsProperties.Text) { null }?.joinToString() ?: ""
        val bad = texts.mapNotNull { n ->
            val at = n.positionOnScreen; val size = n.size
            if (size.width < 2 || size.height < 2) return@mapNotNull null
            val box = ScreenBox(at.x.toInt(), at.y.toInt(), (at.x + size.width).toInt(), (at.y + size.height).toInt())
            WindowCover.coverOf(box, popups.map { it.first })?.let { cover ->
                covered += "\"${n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }?.joinToString()?.take(32)}\" under " +
                    "the popup at $cover (${popups.first { it.first == cover }.second.joinToString(", ").ifEmpty { "no text" }})"
                return@mapNotNull null
            }
            if (n.id !in inBands && WindowCover.coverOf(box, bands) != null) { behind += words(n); return@mapNotNull null }
            // Only text wholly shown is read: a box cut by the sheet's edge or its scroll viewport samples the scrim or the
            // sheet behind it, not the text (the 5th theme card and where's "connect a computer" under the sheet's bottom
            // edge read #838383 on #F4F4F4 and #FFFDF4 on #8C8B86 on the Pixel, 2026-12-01). boundsInWindow is clipped by
            // every ancestor; the floor itself is unchanged.
            val shown = n.boundsInWindow
            if (shown.width < size.width - 1f || shown.height < size.height - 1f) return@mapNotNull null
            val layouts = ArrayList<androidx.compose.ui.text.TextLayoutResult>()
            n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { null }?.action?.invoke(layouts)
            val style = layouts.firstOrNull()?.layoutInput?.style
            val sizeDp = style?.let { with(layouts[0].layoutInput.density) { it.fontSize.toPx() } / density } ?: 16f
            val large = RenderedContrast.isLarge(sizeDp, style?.fontWeight?.weight ?: 400)
            val m = RenderedContrast.measure(px, w, h, at.x.toInt(), at.y.toInt(), (at.x + size.width).toInt(), (at.y + size.height).toInt()) ?: return@mapNotNull null
            read += words(n)
            val floor = RenderedContrast.floor(large)
            if (m.ratio >= floor) null
            else "\"${n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }?.joinToString()?.take(32)}\" ${"%.2f".format(m.ratio)}:1 " +
                "(${RenderedContrast.hex(m.glyph)} on ${RenderedContrast.hex(m.ground)}, needs $floor)"
        }
        check(covered.isEmpty()) { "$step: text covered by another window, not read: ${covered.joinToString("; ")}" }
        check(bad.isEmpty()) { "$step: text under its contrast floor on the device's pixels: ${bad.joinToString("; ")}" }
        return ContrastRead(read, behind)
    }

    /** The texts one still answered for, and the ones behind a pinned band in it. */
    private class ContrastRead(val read: Set<String>, val behind: Set<String>)

    /**
     * Where the sheet's pinned header and footer draw their ground and fade over the list [list] (sheetHeaderBand and
     * sheetFooterBand: only while the list runs on under them), and the ids of the nodes in them, which are read as ever.
     */
    private fun pinnedBands(list: String, density: Float): Pair<List<ScreenBox>, Set<Int>> {
        val at = node(hasTestTag(list)).config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) ?: error("$list has no scroll range")
        val boxes = ArrayList<ScreenBox>(); val ids = HashSet<Int>()
        fun walk(n: SemanticsNode) { ids += n.id; n.children.forEach(::walk) }
        val fade = SheetHeaderBand.FADE.value * density; val below = SheetHeaderBand.BELOW.value * density
        for ((tag, drawn) in listOf("sheet.headerBand" to (at.value() > 0f), "sheet.footerBand" to (at.value() < at.maxValue())))
            for (b in compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()) {
                walk(b)
                if (!drawn) continue
                val p = b.positionOnScreen; val header = tag == "sheet.headerBand"
                boxes += ScreenBox(p.x.toInt(), (if (header) p.y else p.y - fade).toInt(), (p.x + b.size.width).toInt(), (p.y + b.size.height + if (header) below + fade else 0f).toInt())
            }
        return boxes to ids
    }

    /**
     * [checkContrast] of a sheet whose list runs on behind a pinned header and footer (the chats list under its search field):
     * a row there is under the band's ground or its fade, not on screen to read (1.00-1.49:1 on the emulator, 2026-12-25, whose
     * sheet ends in the middle of a row). It is not let off: the list is scrolled on until every such text has been read in the
     * clear, with the sheet pulled up to its full height, as a person would, when its half height has no room for them (the
     * filter's words at the largest text leave about 40 dp of list, 2026-12-25). One that never comes clear fails the step.
     */
    private fun checkContrastScrolled(first: Bitmap, step: String, scopeTag: String, list: String) {
        val one = checkContrast(first, step, scopeTag, list)
        val read = HashSet(one.read); val left = LinkedHashSet(one.behind)
        if (left.isEmpty()) return
        var looks = 0; var pulledUp = false
        // by its words: each row's title is its own, a date or badge two rows share counts once
        while (left.isNotEmpty() && looks < 24) {
            val range = node(hasTestTag(list)).config[SemanticsProperties.VerticalScrollAxisRange]
            if (range.value() >= range.maxValue()) {
                if (pulledUp) break
                pulledUp = true
                val before = node(hasTestTag(list)).size.height
                compose.onAllNodes(hasTestTag(list))[0].performScrollToIndex(0); settle(300)
                compose.onAllNodes(hasTestTag("sheet.headerBand"))[0].performTouchInput { swipe(center, Offset(center.x, center.y - 1_000f), 300) }
                settle(1_000)
                val after = node(hasTestTag(list)).size.height
                log("$step: no room for the list at the sheet's half height ($before px); pulled up ($after px)")
                check(after > before) { "$step: the sheet did not come up to its full height (the list $before px, then $after px)" }
                val up = checkContrast(ins.uiAutomation.takeScreenshot() ?: error("no screenshot at $step, pulled up"), "$step, pulled up", scopeTag, list)
                read += up.read; left -= up.read; left += up.behind - read
                continue
            }
            compose.onAllNodes(hasTestTag(list))[0].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, 80f * ctx.resources.displayMetrics.density) }
            settle(500); looks++
            check(e2eInFront()) { "the e2e app is not in front at $step, scrolled" }
            val next = checkContrast(ins.uiAutomation.takeScreenshot() ?: error("no screenshot at $step, scrolled"), "$step, scrolled", scopeTag, list)
            read += next.read; left -= next.read; left += next.behind - read
        }
        log("$step: behind the pinned bands at first: ${one.behind}; read in the clear after $looks scrolls: ${left.isEmpty()}")
        check(left.isEmpty()) { "$step: text never clear of the sheet's pinned bands, so never read: $left" }
        compose.onAllNodes(hasTestTag(list))[0].performScrollToIndex(0); settle(300)
    }

    // MARK: the theme picker's list, read from the screen

    /**
     * The appearance grid's cells as (id, TalkBack label), in reading order (rows top to bottom, cells left to right), by
     * each cell's laid-out place (positionInRoot), never the clipped boundsInRoot: at the largest text a cell cut by the
     * sheet's scroll viewport reads a clipped top and sorted out of place (teemoon last, 2959b997 and 49a9d250 on the Pixel).
     */
    private fun gridThemes(): List<Pair<String, String?>> =
        compose.onAllNodes(SemanticsMatcher("a theme grid cell") { n ->
            n.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("theme.grid.") == true && n.config.contains(SemanticsProperties.ContentDescription)
        }).fetchSemanticsNodes()
            .sortedWith(compareBy({ it.positionInRoot.y.toInt() }, { it.positionInRoot.x }))
            .map { it.config[SemanticsProperties.TestTag].removePrefix("theme.grid.") to it.config[SemanticsProperties.ContentDescription].firstOrNull() }

    /**
     * The open row's slots as ids, left to right: each slot's laid-out place (SemanticsNode.positionInRoot, never the
     * boundsInRoot a parent may clip), in the order the screen shows them.
     */
    private fun rowThemes(): List<Pair<String, String?>> =
        compose.onAllNodes(SemanticsMatcher("a theme row slot") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("themeRow.slot.") == true },
            useUnmergedTree = true).fetchSemanticsNodes()
            .sortedBy { it.positionInRoot.x + it.size.width / 2f }
            .map { it.config[SemanticsProperties.TestTag].removePrefix("themeRow.slot.") to null }

    /**
     * The picker lists exactly the shown themes, in order (Themes.all: the store build's seven). The list is the one the
     * screen shows (tags and TalkBack labels), held to a literal, so a theme dropped, added, hidden by mistake or moved fails
     * here even when Themes.all moved with it; the grid's labels are "<name> theme" (ThemeCopy.a11y).
     */
    private fun checkThemeOrder(where: String, shown: List<Pair<String, String?>>) {
        val expected = listOf("teemoon", "mochi", "napCat", "pond", "slowSloth", "axolotl", "shiba")
        check(Themes.all.map { it.id.stored } == expected) { "$where: Themes.all is ${Themes.all.map { it.id.stored }}, the tour expects $expected" }
        check(shown.map { it.first } == expected) { "$where lists ${shown.map { it.first }}, expected $expected" }
        val labels = shown.mapNotNull { it.second }
        if (labels.isNotEmpty()) check(labels == expected.map { ThemeCopy.a11y(Themes.of(ThemeId.from(it)!!).name) }) { "$where reads $labels" }
        log("$where: ${shown.map { it.first }} in order")
    }

    // MARK: launching

    private val app get() = ctx.applicationContext as TeemoonApplication
    private fun appTheme(): ThemeId? = app.state?.settings?.appTheme

    /** The theme and the mode, set before the launch: through AppSettings once the app's state exists, else its own preferences. */
    private fun setLook(theme: ThemeId, mode: AppAppearanceMode) {
        val s = app.state?.settings
        if (s != null) { s.appTheme = theme; s.appAppearanceMode = mode; s.generatedTitlesEnabled = true }
        else ctx.getSharedPreferences("teemoon-settings", android.content.Context.MODE_PRIVATE).edit()
            .putString(UserDefaultsKey.APP_THEME, theme.stored).putString(UserDefaultsKey.APP_COLOR_SCHEME, mode.stored)
            .putBoolean(UserDefaultsKey.GENERATED_TITLES_ENABLED, true).commit()
    }

    private fun launch(s: FakeSseServer, theme: ThemeId, mode: AppAppearanceMode, vararg extras: Pair<String, Any>) {
        setLook(theme, mode)
        val intent = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(UiTestSeeding.EXTRA_FLAG, true)
            putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)
            // the "no key" state, except for the grounded turn: NO_BRAVE_KEY would clear the key the grounding seed sets
            if (extras.none { it.first == UiTestSeeding.EXTRA_GROUNDING }) putExtra(UiTestSeeding.EXTRA_NO_BRAVE_KEY, true)
            putExtra(UiTestSeeding.EXTRA_LOCAL_ENDPOINT, s.baseUrl)
            putExtra(UiTestSeeding.EXTRA_LOCAL_MODEL, "fake-model")
            for ((k, v) in extras) when (v) { is Boolean -> putExtra(k, v); else -> putExtra(k, v.toString()) }
        }
        scenario?.close(); scenario = ActivityScenario.launch(intent)
        // The first frame within 2 s of the look change (2026-12-05): on e9fb2c08 the activity relaunched for dark went RESUMED
        // and "Displayed", then drew nothing for 20 s, every theme on the Pixel (a composition inside the title pill's measure,
        // fix/120-ime-dark). The 20 s wait it had read that as a slow start; a blank screen is a failure of its own.
        val shown = android.os.SystemClock.uptimeMillis()
        waitFor("the first frame within 2 s of the look change (${theme.stored} ${mode.stored})", 2_000) { tagExists("chat.composer") }
        log("${theme.stored} ${mode.stored} first frame ${android.os.SystemClock.uptimeMillis() - shown} ms after the launch")
        Thread.sleep(2_500)   // the seed runs off the main thread
        setLook(theme, mode)   // the first launch made the state: say it again through it
        check(appTheme() == theme) { "the theme did not take: ${appTheme()}" }
        settle(500)
        waitFor("the chat drawn within 2 s of the look said again (${theme.stored} ${mode.stored})", 2_000) { tagExists("chat.composer") }
    }

    // MARK: the character's size, keyboard down and up

    /**
     * The character's frame (px): its art node's laid-out box (positionInRoot and size, not the clipped boundsInRoot: a peeker
     * is clipped at the composer's edge), placed against the composer's top-right corner, the seat it sits on, so the keyboard
     * lifting the composer moves nothing in it. Null in a build or theme without one.
     */
    private fun characterFrame(theme: ThemeId): androidx.compose.ui.geometry.Rect? {
        compose.waitForIdle()
        val art = (compose.onAllNodes(hasTestTag("chat.jumpCharacter.art"), useUnmergedTree = true).fetchSemanticsNodes() +
            compose.onAllNodes(hasTestTag("theme.mascot"), useUnmergedTree = true).fetchSemanticsNodes()).firstOrNull() ?: return null
        val panel = node(hasTestTag("chat.panel"))
        val corner = androidx.compose.ui.geometry.Offset(panel.positionInRoot.x + panel.size.width, panel.positionInRoot.y)
        return androidx.compose.ui.geometry.Rect(art.positionInRoot - corner, androidx.compose.ui.geometry.Size(art.size.width.toFloat(), art.size.height.toFloat()))
    }

    /**
     * One frame for the character everywhere (2026-12-05): the same size and the same place on the composer's corner with the
     * keyboard down and up (2026-12-03), on an empty chat and in a chat. Within 1 px (the idle's bob is drawn, not laid out).
     */
    private fun sameCharacterFrame(where: String, a: androidx.compose.ui.geometry.Rect?, b: androidx.compose.ui.geometry.Rect?) {
        if (a == null && b == null) { log("$where: no character drawn, frame check skipped"); return }
        log("$where: the character $a / $b px from the composer's corner")
        check(a != null && b != null && kotlin.math.abs(a.left - b.left) <= 1f && kotlin.math.abs(a.top - b.top) <= 1f &&
            kotlin.math.abs(a.width - b.width) <= 1f && kotlin.math.abs(a.height - b.height) <= 1f) { "$where: the character's frame is $a then $b px" }
    }

    /**
     * The end of a chat (the maintainer 2026-12-03 on the iPhone: "Is there too much vertical padding at the end?"; the review's rule for both
     * apps): the last line's bottom to the composer's top edge is the character's visible height above the composer + 12dp, or
     * 16dp with none, within 4dp on a device. Read from positionInRoot and the laid-out size, never the clipped boundsInRoot.
     *
     * The rule is for the list at its END: no reserved room under the reply. The tour's chat is one exchange, and there the
     * prompt is pinned at the top and the reply grows into reserved room below it (the phase-A slack, ChatScreen's
     * placeholderPx: as on iOS and in the Claude iOS and ChatGPT apps), so the space under it is intended, not end padding. The rule is held
     * only where the content overflows the room: the transcript scrolled (its scroll range's value above 0). Not scrolled,
     * the gap is logged for the record and not held (49a9d250 failed every theme on it: mochi 162.7 dp against 60). The
     * slack's size alone does not tell the states apart: at a long chat's end it is laid out too, below the composer's edge.
     * At the largest text the tour's reply overflows, and the rule is held; motion/EndInsetTest holds it on a long chat.
     */
    private fun endGap(theme: ThemeId, where: String) {
        compose.waitForIdle()
        fun top(n: SemanticsNode) = n.positionInRoot.y
        fun bottom(n: SemanticsNode) = n.positionInRoot.y + n.size.height
        val d = ctx.resources.displayMetrics.density
        val edge = top(node(hasTestTag("chat.panel")))
        val last = compose.onAllNodes(hasText("Paragraph 2:", substring = true), useUnmergedTree = true).fetchSemanticsNodes().maxOfOrNull { bottom(it) }
            ?: error("$where: the reply's last paragraph is not laid out")
        val art = (compose.onAllNodes(hasTestTag("chat.jumpCharacter.art"), useUnmergedTree = true).fetchSemanticsNodes() +
            compose.onAllNodes(hasTestTag("theme.mascot"), useUnmergedTree = true).fetchSemanticsNodes()).firstOrNull()
        val visible = art?.let { ((edge - top(it)) / d).coerceAtLeast(0f) } ?: 0f
        val gap = (edge - last) / d; val want = if (visible > 0.5f) visible + 12f else 16f
        val scrolled = node(hasTestTag("chat.transcript")).config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.value?.invoke() ?: 0f
        if (scrolled < 1f) {
            val slack = compose.onAllNodes(hasTestTag("chat.slack"), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.let { it.size.height / d }
            log("$where: the chat fits its room (not scrolled), the reply grows into reserved room (slack ${slack?.let { "%.1f".format(it) }} dp): " +
                "the end gap ${"%.1f".format(gap)} dp, the character's visible ${"%.1f".format(visible)} dp; the end rule is not held here")
            return
        }
        log("$where: the end gap ${"%.1f".format(gap)} dp, the character's visible ${"%.1f".format(visible)} dp, wants ${"%.1f".format(want)}")
        check(kotlin.math.abs(gap - want) <= 4f) { "$where: the last line ends ${"%.1f".format(gap)} dp above the composer, wants ${"%.1f".format(want)} (visible ${"%.1f".format(visible)} + 12)" }
    }

    /**
     * The composer edge (the maintainer 2026-12-04, via review; iOS tests 7c709b1f, fix 6aa2bc9f): text is fully sharp down to the composer's top
     * with no band above it, and runs on faint and blurred (7 dp under the ground's wash, 2026-12-05) in the margin under the panel. Every theme, light and dark, keyboard down
     * and up (the tour's passes). Two reads:
     *  - the band's START, from the transcript's own `chat.edgeBlurStart` marker (a 1 dp node the host lays at the band's top): it
     *    is the panel's top, to the pixel. A geometry read is exact where a pixel read is not; and
     *  - the pixels, as the iOS tour reads them: the Laplacian's variance over the luminance's, over the last line of the chat
     *    (which the end rule keeps at least 16 dp, or the character's height + 12, above the panel, so above the band) against a
     *    line in the sharp zone: the last line is at least 0.7 as sharp. Two DIFFERENT lines are compared (iOS compares the same text
     *    with and without the band, hence its 0.99), so the ratio of two sharp lines follows their content: a short last line over the
     *    dark themes' dot ground read 0.94 on the Pixel (a8bca203, every dark theme), 0.64-0.94 offline over the same shots; the same
     *    last line through the 2 dp margin blur reads 0.001-0.002. 0.7 stays hundreds of times above any blur. Skipped, and logged, when no other line sits wholly in the sharp zone, or the mode is the fade
     *    (the high-contrast text setting): there the band is a solid ground, no blur to measure.
     */
    private fun composerEdgeSharp(theme: ThemeId, label: String, where: String) {
        compose.waitForIdle()
        val d = ctx.resources.displayMetrics.density
        val panelTop = node(hasTestTag("chat.panel")).positionInRoot.y
        val marker = compose.onAllNodes(hasTestTag("chat.edgeBlurStart"), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
        val tag = "${theme.stored} $label $where"
        if (marker == null) { log("TOUR EDGE $tag: no blur band (the fade: the high-contrast setting)"); return }
        val start = marker.positionInRoot.y
        log("TOUR EDGE $tag: band starts ${"%.1f".format((panelTop - start) / d)} dp above the panel's top")
        check(kotlin.math.abs((panelTop - start) / d) <= 1f) { "$tag: the blur starts ${"%.1f".format((panelTop - start) / d)} dp above the composer's top, wants 0" }
        val bmp = shot(theme, label, "edge-" + where.replace(", ", "-").replace(' ', '-'))
        val titleBottom = node(hasTestTag("chat.titleBar")).let { it.positionInRoot.y + it.size.height }
        val w = bmp.width
        val xs = (24 * d).toInt() until (w - 150 * d).toInt()
        fun sharpness(y0: Int, y1: Int): Double {
            val ys = y0.coerceAtLeast(1) until y1.coerceAtMost(bmp.height - 1)
            if (ys.isEmpty()) return 0.0
            val row = IntArray(w); val lum = Array(ys.last - ys.first + 3) { DoubleArray(w) }
            for ((i, y) in (ys.first - 1..ys.last + 1).withIndex()) { bmp.getPixels(row, 0, w, 0, y, w, 1); for (x in 0 until w) { val c = row[x]; lum[i][x] = 0.299 * ((c shr 16) and 255) + 0.587 * ((c shr 8) and 255) + 0.114 * (c and 255) } }
            var ls = 0.0; var ls2 = 0.0; var vs = 0.0; var vs2 = 0.0; var n = 0.0
            for (i in 1..ys.last - ys.first + 1) for (x in xs) { val v = lum[i][x]; val lap = 4 * v - lum[i][x - 1] - lum[i][x + 1] - lum[i - 1][x] - lum[i + 1][x]; ls += lap; ls2 += lap * lap; vs += v; vs2 += v * v; n += 1 }
            val lapVar = ls2 / n - (ls / n) * (ls / n); val lumVar = vs2 / n - (vs / n) * (vs / n)
            return if (lumVar > 1) lapVar / lumVar else 0.0
        }
        val paragraphs = (0..2).flatMap { i -> compose.onAllNodes(hasText("Paragraph $i:", substring = true), useUnmergedTree = true).fetchSemanticsNodes() }
        val last = paragraphs.filter { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text.startsWith("Paragraph 2:") } == true }.maxByOrNull { it.positionInRoot.y + it.size.height }
            ?: run { log("TOUR EDGE $tag: the reply's last paragraph is not laid out; the band's start was read"); return }
        val lastBottom = last.positionInRoot.y + last.size.height
        if (lastBottom > start - 1) { log("TOUR EDGE $tag: the last line ends inside the band (the chat is not at its end here); the band's start was read"); return }
        val lastLine = sharpness((lastBottom - 14 * d).toInt(), (lastBottom - d).toInt())
        // a reference line wholly in the sharp zone: under the title's ground and above the band
        val ref = paragraphs.filter { it !== last }.map { it.positionInRoot.y + 1 * d }.firstOrNull { it >= titleBottom + 8 * d && it + 14 * d <= start - 14 * d }
        if (ref == null) { log("TOUR EDGE $tag: last line sharpness ${"%.3f".format(lastLine)}; no other line in the sharp zone to compare; the band's start was read"); return }
        val refLine = sharpness(ref.toInt(), (ref + 13 * d).toInt())
        log("TOUR EDGE $tag: last line sharpness ${"%.3f".format(lastLine)}, reference line ${"%.3f".format(refLine)}, ratio ${"%.2f".format(lastLine / kotlin.math.max(refLine, 1e-6))}")
        check(lastLine >= 0.7 * refLine) { "$tag: the last line, above the composer, is not fully sharp: sharpness ${"%.3f".format(lastLine)} against ${"%.3f".format(refLine)}" }
    }

    // MARK: finding and driving

    private fun tagExists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun exists(text: String) = compose.onAllNodes(hasText(text, substring = true) or hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty()
    private fun headerShows(title: String) = compose.onAllNodes(hasTestTag("chat.titleBlock") and hasText(title)).fetchSemanticsNodes().isNotEmpty()
    private fun node(m: SemanticsMatcher): SemanticsNode = compose.onAllNodes(m).fetchSemanticsNodes().also { check(it.isNotEmpty()) { "no node: ${m.description}" } }[0]
    private fun settle(ms: Long = 600) { compose.waitForIdle(); Thread.sleep(ms) }
    private fun waitFor(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        try { compose.waitUntil(timeoutMs) { runCatching(cond).getOrDefault(false) } }
        catch (e: ComposeTimeoutException) { throw AssertionError("timed out after $timeoutMs ms waiting for $what", e) }
    }
    /** How long a tap is given to land before the next one: the largest text lays out slowly, and a retried tap can undo the first. */
    private val LAND_MS = 6_000L
    private fun tapDescribed(label: String) {
        waitFor("\"$label\"") { compose.onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().isNotEmpty() }
        val all = compose.onAllNodes(hasContentDescription(label)); all[all.fetchSemanticsNodes().size - 1].performClick(); settle()
    }
    /** Taps the control described [label] until [landed] holds (up to three taps, each given time to land). */
    private fun tapUntil(label: String, what: String, landed: () -> Boolean) = tapUntil({ tapDescribed(label) }, what, landed = landed)
    /** Taps by [tap] until [landed] holds: a tap during a sheet's or a page's slide can be lost (blue and cloud sheep, 2026-11-30). */
    private fun tapUntil(tap: () -> Unit, what: String, landMs: Long = 3_000, landed: () -> Boolean) {
        repeat(3) {
            if (runCatching(landed).getOrDefault(false)) return
            tap()
            val end = System.currentTimeMillis() + landMs
            while (System.currentTimeMillis() < end) { if (runCatching(landed).getOrDefault(false)) return; Thread.sleep(150) }
        }
        waitFor(what, 5_000, landed)
    }
    private fun tapText(text: String, last: Boolean = false) {
        waitFor("\"$text\"") { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        val all = compose.onAllNodes(hasText(text)); val i = if (last) all.fetchSemanticsNodes().size - 1 else 0
        all[i].let { runCatching { it.performScrollTo() }; it.performClick() }; settle()
    }
    private fun tapTag(tag: String) {
        waitFor(tag) { tagExists(tag) }
        // idle between the scroll and the click, so the click reads the bounds the scroll left
        compose.onAllNodes(hasTestTag(tag))[0].let { runCatching { it.performScrollTo() }; compose.waitForIdle(); it.performClick() }; settle()
    }

    private fun windowAndInset(type: Int): Pair<Int, Int> {
        var h = 0; var inset = 0
        scenario!!.onActivity { a ->
            val decor = a.window.decorView
            h = decor.height
            val i = ViewCompat.getRootWindowInsets(decor)?.getInsets(type)
            inset = if (type == WindowInsetsCompat.Type.statusBars()) i?.top ?: 0 else i?.bottom ?: 0
        }
        return h to inset
    }
    private fun imeVisible(): Boolean {
        var on = false
        scenario!!.onActivity { a -> on = ViewCompat.getRootWindowInsets(a.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        return on
    }
    private var composerTapAt = Long.MIN_VALUE / 2
    /**
     * One tap on the composer, never the second half of a double tap. A test's touches carry the test clock's time, and with the
     * animations off that clock stands still while the test sleeps: two taps seconds apart reached the field under 300 ms apart,
     * a double tap, which opens the text menu ("Autofill") and not the keyboard (every theme's guards on the emulator, 2026-12-25).
     */
    private fun tapComposer() {
        val apart = android.view.ViewConfiguration.getDoubleTapTimeout() + 100L
        val since = compose.mainClock.currentTime - composerTapAt
        if (since < apart) { log("composer tap: $since ms on the test clock since the last one; the clock is moved on"); compose.mainClock.advanceTimeBy(apart - since) }
        compose.onAllNodes(hasTestTag("chat.composer"))[0].performClick()
        composerTapAt = compose.mainClock.currentTime
        settle()
    }
    /** The keyboard down through the window's insets controller: never system back. */
    private fun hideKeyboard() {
        scenario!!.onActivity { a -> WindowCompat.getInsetsController(a.window, a.window.decorView).hide(WindowInsetsCompat.Type.ime()) }
        settle()
    }

    // MARK: screenshots, only of the e2e app

    private fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }

    /** The e2e app is the resumed activity AND owns the window with input focus (a system dialog over it does not count). */
    private fun e2eInFront(): Boolean {
        val pkg = ctx.packageName
        val active = runCatching { ins.uiAutomation.rootInActiveWindow?.packageName?.toString() }.getOrNull()
        val resumed = shell("dumpsys activity activities").lineSequence().firstOrNull { it.contains("topResumedActivity") || it.contains("mResumedActivity") }.orEmpty()
        return active == pkg && resumed.contains(" $pkg/")
    }

    private fun shot(theme: ThemeId, label: String, name: String): Bitmap {
        compose.waitForIdle(); Thread.sleep(400)
        check(e2eInFront()) { "the e2e app is not in front at $name: no screenshot taken" }
        val bmp = ins.uiAutomation.takeScreenshot() ?: error("no screenshot at $name")
        val dir = File(ctx.getExternalFilesDir(null), "smoke/${theme.stored}/$label").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bmp
    }

    /** Every text and description in the tree, for a failure's log line. */
    private fun onScreen(): String = compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes().flatMap { n ->
        n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }.orEmpty().map { it.text } +
            n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { null }.orEmpty() }
        .filter { it.isNotBlank() }.distinct().take(60).joinToString(" | ") { it.take(30) }

    private fun log(s: String) {
        Log.w("teemoon", "[smoke] $s")
        ins.sendStatus(2, android.os.Bundle().apply { putString("smoke", s) })
        // kept beside the shots, so tools/smoke_tour.sh pulls it (2026-12-04: every theme's one-exchange end gap was only
        // in logcat, which the tour does not keep)
        runCatching { File(ctx.getExternalFilesDir(null), "smoke").apply { mkdirs() }.resolve("log.txt").appendText("$s\n") }
    }

}
