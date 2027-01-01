package ai.teemoon.app

// android-only: rotating the phone, driven WITHOUT a compose test rule, so the app's own dispatcher runs its effects.
//
// Why no rule (2026-12-06, the 1.2.0 journeys triage): the compose test rule (createEmptyComposeRule, ComposeRules.kt) puts
// every composition's effects on its own interceptor, which resumes a waiting snapshotFlow collector INLINE when a snapshot is
// applied. A rotation that shrinks the transcript's room subcomposes inside a measure pass (BoxWithConstraints), the apply
// resumes ChatScreen's keyboard-room collector right there, its listState.scrollBy forces a remeasure, and Compose throws
// "performMeasureAndLayout called during measure layout" (ChatScreen.kt, the keyboard-room LaunchedEffect). The app's own
// dispatcher (AndroidUiDispatcher) posts that resume to the next frame instead, so the throw was the harness's, not the
// app's: rotatingMidStreamKeepsTheStream threw it under the journeys' rule (Journey.kt) on every sha back to 9b383267. Here the screen is
// read through the semantics owner of the activity's compose views and driven by semantics actions, on the main thread,
// with no rule installed — the same dispatch a user's phone has. (Scrolling one frame later in the app is a 1.2.1 item.)
//
// Rotation is a SYSTEM setting on the phone the run is on (the owner's Pixel too): every test here reads
// accelerometer_rotation and user_rotation before it rotates and writes back exactly those values after, pass or fail
// (keepingRotation). UiAutomation's ROTATION_UNFREEZE is never used: it turns auto-rotate ON whatever the owner had.
// tools/device.sh records and restores the same two settings around the whole run, for a run killed mid-test.

import android.app.Activity
import android.content.Intent
import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class RotationJourneysTest {
    @get:Rule val pageSizeDialog = PageSizeDialogRule()
    private val ins get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = ins.targetContext
    private var scenario: ActivityScenario<MainActivity>? = null
    private var server: FakeSseServer? = null

    /** The first send asks for notifications, and the system's dialog takes the window (TitlesJourneyTest, 2026-11-30). */
    @Before fun grantNotifications() { ins.uiAutomation.grantRuntimePermission(ctx.packageName, android.Manifest.permission.POST_NOTIFICATIONS) }
    @After fun tearDown() { scenario?.close(); server?.close() }

    /** I5 (here, not with the other journeys): rotating the phone mid-stream — the stream continues to its end, and the reply lands. */
    @Test fun rotatingMidStreamKeepsTheStream() {
        val s = FakeSseServer(lines = 40, delayMs = 30).also { server = it }
        launch(s)
        keepingRotation {
            send("turn me around")
            waitFor("the turn to start", 20_000) { tagExists("chat.stop") }
            rotate(UiAutomation.ROTATION_FREEZE_90, Surface.ROTATION_90); Thread.sleep(2_500)
            rotate(UiAutomation.ROTATION_FREEZE_0, Surface.ROTATION_0); Thread.sleep(1_500)
            waitFor("the turn to end", 60_000) { !tagExists("chat.stop") }
            waitFor("the reply's last paragraph", 10_000) { exists("Paragraph 39:") }
            assertFalse("the rotation broke the turn", tagExists("chat.error"))
            // turns only: the chat-title request after the first reply is not a re-send (FakeSseServer.turnBodies)
            assertEquals("the rotation re-sent the turn", 1, s.turnBodies.size)
        }
    }

    /**
     * The smoke tour's rotation check: in a chat with a reply and the keyboard up, rotate to landscape and back.
     * The keyboard is still up, the last message the reader saw is where it was, and the run logged no "performMeasureAndLayout
     * called during measure layout".
     *
     * RED on the teemoon AVD over 22f71a2e (2026-12-06, 4 of 4 runs): the keyboard holds and nothing is logged, but the reply's
     * last line comes back 242 px lower, under the composer (its bottom 1151 -> 1393 px; the composer's top at 1289). An app
     * defect: the end hold in ChatScreen (the re-theme hold, now also on a width change) fixed it (fix/120-rotate-keyboard,
     * 1151 -> 1151 px on the AVD), and tools/smoke_tour.sh runs this check after the tour since.
     *
     * "Where it was": the bottom of the last transcript line above the composer, read in window px before and after. Portrait
     * to portrait with the same keyboard is the same room, and the layout is deterministic, so a held place reads the same to
     * the pixel; the tolerance is [HOLD_TOLERANCE_DP] (2 dp) only for the keyboard-room collector's own 1 px "at the end"
     * slop (ChatScreen: overflow() <= 1) and density rounding. Anything larger is a line visibly moved.
     */
    @Test fun rotatingWithTheKeyboardUpHoldsTheKeyboardAndThePlace() {
        val s = FakeSseServer(lines = 12).also { server = it }   // a reply taller than the room once the keyboard is up
        launch(s)
        val since = "%.3f".format(java.util.Locale.ROOT, System.currentTimeMillis() / 1000.0)
        send("rotate me")
        waitFor("the reply", 60_000) { exists("Paragraph 11:") && !tagExists("chat.stop") }
        Thread.sleep(1_000)
        keyboardUp()
        // a draft with the cursor inside it: both survive the turn too (the two-pane landscape draws the composer anew)
        action("chat.composer") { it.config.getOrNull(SemanticsActions.SetText)?.action?.invoke(AnnotatedString("and turned")) }
        action("chat.composer") { it.config.getOrNull(SemanticsActions.SetSelection)?.action?.invoke(3, 3, false) }
        settle()
        val before = lastLine() ?: error("no transcript line above the composer with the keyboard up: ${onScreen()}")
        log("before: \"${before.first.take(24)}\" bottom ${before.second.bottom} px, composer panel top ${panelTop()} px, keyboard up"); shot("1-before")
        var landscapeKeyboard = false
        keepingRotation {
            rotate(UiAutomation.ROTATION_FREEZE_90, Surface.ROTATION_90); settle()
            landscapeKeyboard = imeVisible(); shot("2-landscape"); assertComposerInUse("landscape")
            log("landscape: keyboard ${if (landscapeKeyboard) "up" else "DOWN"}")
            rotate(UiAutomation.ROTATION_FREEZE_0, Surface.ROTATION_0); settle()
        }
        val heldUp = imeVisible()
        val after = line(before.first)
        log("after: keyboard ${if (heldUp) "up" else "DOWN"}, \"${before.first.take(24)}\" bottom ${after?.bottom} px, composer panel top ${panelTop()} px"); shot("3-after")
        val errors = shell("logcat -d -T $since -e performMeasureAndLayout").lineSequence().filter { it.contains("called during measure layout") }.toList()
        log("logcat since $since: ${errors.size} \"performMeasureAndLayout called during measure layout\"")
        assertTrue("the rotation logged \"performMeasureAndLayout called during measure layout\": ${errors.take(3)}", errors.isEmpty())
        assertTrue("the keyboard went down in landscape", landscapeKeyboard)
        assertTrue("the keyboard did not survive the rotation back", heldUp)
        assertComposerInUse("back in portrait")
        assertTrue("\"${before.first.take(24)}\" is no longer on screen after the rotation: ${onScreen()}", after != null && after.height > 0f)
        val tolPx = HOLD_TOLERANCE_DP * ctx.resources.displayMetrics.density
        assertTrue("the last line moved ${after!!.bottom - before.second.bottom} px (tolerance ${tolPx} px): from ${before.second} to $after",
            abs(after.bottom - before.second.bottom) <= tolPx)
    }

    /**
     * protects: at the two-pane width the chat lies beside the chats list on every turn, not only the first. On the emulator
     * (2026-12-22) a second turn to landscape drew the chat from the window's left edge, its title and composer under the list and
     * the right of the window empty: the place the split leaves for the chat was read before the new pane had been placed.
     */
    @Test fun aSecondTurnKeepsTheChatBesideTheList() {
        val s = FakeSseServer(lines = 3).also { server = it }
        launch(s)
        send("turn twice")
        waitFor("the reply", 60_000) { exists("Paragraph 2:") && !tagExists("chat.stop") }
        keepingRotation {
            rotate(UiAutomation.ROTATION_FREEZE_90, Surface.ROTATION_90); settle(); assertChatBesideList("first turn")
            rotate(UiAutomation.ROTATION_FREEZE_0, Surface.ROTATION_0); settle()
            rotate(UiAutomation.ROTATION_FREEZE_90, Surface.ROTATION_90); settle(); shot("second-landscape"); assertChatBesideList("second turn")
            rotate(UiAutomation.ROTATION_FREEZE_0, Surface.ROTATION_0); settle()
        }
    }

    /** A window under 600 dp on its short side (any ordinary phone) keeps the phone layout on its side: no list beside the chat. */
    private fun assertChatBesideList(where: String) = onMain { a ->
        val window = a.window.decorView.let { v -> DuoLayout.expanded(v.width / v.resources.displayMetrics.density, v.height / v.resources.displayMetrics.density) }
        if (!window) { assertTrue("$where: two panes on a phone", semantics(a).none { tagOf(it) == "sidebar" }); return@onMain }
        val list = semantics(a).first { tagOf(it) == "sidebar" }.boundsInWindow
        val field = semantics(a).first { tagOf(it) == "chat.composer" }.boundsInWindow
        assertTrue("$where: no chats list beside the chat", list.width > 0f)
        assertTrue("$where: the composer's field (left ${field.left}) is under the chats list (right ${list.right})", field.left >= list.right - 1f)
    }

    /**
     * The rotate-keyboard proof clip (tools/proof_clips.sh rotate-keyboard; the proof-clip rule): a chat with a
     * long reply, the composer tapped and a line typed, the phone turned to landscape and back. Here, not in ProofClipsTest:
     * that class runs under a compose rule, and a rotation under the rule throws the harness's measure-in-measure (above).
     * It records what happens and asserts nothing about the place: rotatingWithTheKeyboardUpHoldsTheKeyboardAndThePlace is
     * the check. It does nothing unless the script asks for it (-e clip rotate-keyboard), so a class run records nothing.
     * The recording starts only with the e2e app in front and must end with it in front (ProofClipsTest.Clip's rule).
     */
    @Test fun rotateKeyboardClip() {
        // a no-op unless the script asks: an assumption would be reported as a failure in the suite's XML (device.sh)
        if (InstrumentationRegistry.getArguments().getString("clip") != "rotate-keyboard") return
        val s = FakeSseServer(lines = 12).also { server = it }
        launch(s)
        send("tell me a long one")
        waitFor("the reply", 60_000) { exists("Paragraph 11:") && !tagExists("chat.stop") }
        Thread.sleep(1_500)
        val id = "rotate-keyboard"; val limitS = 14   // the cutter takes the idle out: the clip is ≤ 10 s
        val out = java.io.File(ctx.getExternalFilesDir(null), "proofclips").apply { mkdirs() }
        check(e2eInFront()) { "the e2e app is not in front before the recording: nothing recorded" }
        shell("rm -f /sdcard/proofclip-$id.mp4")
        val pfd = ins.uiAutomation.executeShellCommand("screenrecord --verbose --bit-rate 8000000 --time-limit $limitS /sdcard/proofclip-$id.mp4")
        val t0 = android.os.SystemClock.uptimeMillis(); var firstFrameMs = 0L
        val done = java.util.concurrent.CountDownLatch(1)
        kotlin.concurrent.thread(isDaemon = true) {
            ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().useLines { ls -> ls.forEach { if (it.contains("Content area") && firstFrameMs == 0L) firstFrameMs = android.os.SystemClock.uptimeMillis() - t0; Log.w("teemoon", "[clip] $id $it") } }
            done.countDown()
        }
        Thread.sleep(1_000)
        val composer = shown().first { it.tag == "chat.composer" }.bounds.center
        val tapAt = android.os.SystemClock.uptimeMillis() - t0
        keyboardUp()
        action("chat.composer") { it.config.getOrNull(SemanticsActions.SetText)?.action?.invoke(AnnotatedString("and turned")) }
        settle()
        log("clip before: ${lastLine()?.let { "\"${it.first.take(16)}\" bottom ${it.second.bottom}" }}, composer panel top ${panelTop()}")
        keepingRotation {
            rotate(UiAutomation.ROTATION_FREEZE_90, Surface.ROTATION_90); Thread.sleep(1_000)
            rotate(UiAutomation.ROTATION_FREEZE_0, Surface.ROTATION_0); settle()
        }
        log("clip after: keyboard ${if (imeVisible()) "up" else "DOWN"}, \"Paragraph 11:\" bottom ${shown().firstOrNull { "chat.transcript" in it.ancestors && it.text.startsWith("Paragraph 11:") }?.bounds?.bottom}, composer panel top ${panelTop()}")
        val left = limitS * 1000L - (android.os.SystemClock.uptimeMillis() - t0)
        assertTrue("the recording never ended", done.await(left + 8_000, java.util.concurrent.TimeUnit.MILLISECONDS))
        check(e2eInFront()) { "the e2e app was not in front when the recording ended: the clip is not kept" }
        java.io.File(out, "$id.taps.json").writeText("[{\"t\": ${String.format(java.util.Locale.US, "%.3f", (tapAt - firstFrameMs) / 1000.0)}, \"x\": ${composer.x.toInt()}, \"y\": ${composer.y.toInt()}}]\n")
        java.io.File(out, "$id.gaps.json").writeText("[]\n")
    }
    /** ProofClipsTest's check: the e2e app's window is the active one and its activity the top resumed one. */
    private fun e2eInFront(): Boolean {
        val pkg = ctx.packageName
        val active = runCatching { ins.uiAutomation.rootInActiveWindow?.packageName?.toString() }.getOrNull()
        val resumed = shell("dumpsys activity activities").lineSequence().firstOrNull { it.contains("topResumedActivity") || it.contains("mResumedActivity") }.orEmpty()
        return active == pkg && resumed.contains(" $pkg/")
    }

    private fun assertComposerInUse(where: String) = onMain { a ->
        val c = semantics(a).first { tagOf(it) == "chat.composer" }.config
        assertEquals("$where: the field lost its focus", true, c.getOrNull(SemanticsProperties.Focused))
        assertEquals("$where: the draft", "and turned", c.getOrNull(SemanticsProperties.EditableText)?.text)
        assertEquals("$where: the cursor", androidx.compose.ui.text.TextRange(3), c.getOrNull(SemanticsProperties.TextSelectionRange))
    }

    // MARK: the rotation, put back as found

    /** Runs [block] and writes back accelerometer_rotation and user_rotation as they were, pass or fail; checks they read so after. */
    private fun keepingRotation(block: () -> Unit) {
        val acc = systemSetting("accelerometer_rotation"); val user = systemSetting("user_rotation")
        log("rotation settings before: accelerometer_rotation=$acc user_rotation=$user")
        var ok = false
        try { block(); ok = true } finally {
            putBack("user_rotation", user); putBack("accelerometer_rotation", acc)
            val acc2 = systemSetting("accelerometer_rotation"); val user2 = systemSetting("user_rotation")
            log("rotation settings after: accelerometer_rotation=$acc2 user_rotation=$user2")
            if (ok) { assertEquals("accelerometer_rotation not put back", acc, acc2); assertEquals("user_rotation not put back", user, user2) }
        }
    }
    private fun systemSetting(k: String) = shell("settings get system $k").trim()
    private fun putBack(k: String, v: String) {
        if (v.isEmpty() || systemSetting(k) == v) return
        if (v == "null") shell("settings delete system $k") else shell("settings put system $k $v")
    }
    private fun rotate(freeze: Int, expect: Int) {
        assertTrue("UiAutomation refused the rotation", ins.uiAutomation.setRotation(freeze))
        waitFor("the display at rotation $expect", 10_000) { onMain { a -> a.window.decorView.display?.rotation == expect } }
    }

    // MARK: the screen, through the activity's semantics owners (main thread), never a compose rule

    private fun launch(s: FakeSseServer) {
        val intent = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); putExtra(UiTestSeeding.EXTRA_FLAG, true)
            putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true); putExtra(UiTestSeeding.EXTRA_NO_BRAVE_KEY, true)
            putExtra(UiTestSeeding.EXTRA_AVAILABLE_MB, 8_000); putExtra(UiTestSeeding.EXTRA_RAM_GB, 8)
            putExtra(UiTestSeeding.EXTRA_LOCAL_ENDPOINT, s.baseUrl); putExtra(UiTestSeeding.EXTRA_LOCAL_MODEL, "fake-model")
        }
        scenario?.close(); scenario = ActivityScenario.launch(intent)
        waitFor("the chat", 20_000) { tagExists("chat.composer") }
        Thread.sleep(2_500)   // the seed runs off the main thread
    }
    private fun send(text: String) {
        action("chat.composer") { it.config.getOrNull(SemanticsActions.SetText)?.action?.invoke(AnnotatedString(text)) }
        Thread.sleep(300)
        click("chat.send")
    }
    private fun keyboardUp() {
        click("chat.composer")
        runCatching { waitFor("the keyboard", 5_000) { imeVisible() } }.onFailure {
            onMain { a -> WindowCompat.getInsetsController(a.window, a.window.decorView).show(WindowInsetsCompat.Type.ime()) }
            waitFor("the keyboard", 5_000) { imeVisible() }
        }
        Thread.sleep(1_000)   // up once is not up (SmokeTourTest, fix/120-ime-dark)
        check(imeVisible()) { "the keyboard went away within 1 s of tapping the composer" }
    }

    private class Shown(val tag: String?, val text: String, val bounds: Rect, val ancestors: List<String>)
    /**
     * On the main thread with the resumed activity, WITHOUT waiting for the main thread to go idle first. ActivityScenario.onActivity
     * waits for idle, and a streaming reply draws every frame until it ends (about 20 s for this file's 40 paragraphs, as wanted:
     * the text is arriving), so every read waited the turn out and "the turn to start" was never seen. Between activities
     * (a turn of the phone) it falls back to the scenario's own wait.
     */
    private fun <T> onMain(block: (Activity) -> T): T {
        var r: Result<T>? = null
        ins.runOnMainSync {
            val a = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).firstOrNull { it is MainActivity }
            if (a != null) r = runCatching { block(a) }
        }
        if (r == null) scenario!!.onActivity { a -> r = runCatching { block(a) } }
        return r!!.getOrThrow()
    }
    private fun roots(a: Activity): List<ViewRootForTest> = ArrayList<ViewRootForTest>().also { out ->
        fun walk(v: View) { if (v is ViewRootForTest) out += v; if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(a.window.decorView)
    }
    private fun semantics(a: Activity): List<SemanticsNode> = roots(a).flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }
    private fun tagOf(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.TestTag)
    private fun shown(): List<Shown> = onMain { a ->
        semantics(a).map { n ->
            val text = (n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)?.text) +
                n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString(" ")
            Shown(tagOf(n), text, n.boundsInWindow, generateSequence(n.parent) { it.parent }.mapNotNull(::tagOf).toList())
        }
    }
    private fun tagExists(tag: String) = shown().any { it.tag == tag }
    private fun exists(text: String) = shown().any { it.text.contains(text) }
    private fun action(tag: String, act: (SemanticsNode) -> Any?) = onMain { a ->
        val n = semantics(a).firstOrNull { tagOf(it) == tag } ?: error("no node tagged $tag")
        checkNotNull(act(n)) { "$tag took no action" }
    }
    /** The node's own click, or its nearest clickable ancestor's: a semantics action, so it cannot land in another window. */
    private fun click(tag: String) {
        waitFor(tag, 20_000) { tagExists(tag) }
        action(tag) { n -> generateSequence(n) { it.parent }.firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick)?.action }?.invoke() }
        Thread.sleep(600)
    }
    private fun imeVisible(): Boolean = onMain { a -> ViewCompat.getRootWindowInsets(a.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
    /** The transcript line with the lowest bottom that is wholly above the composer's panel: what the reader sees last. */
    private fun lastLine(): Pair<String, Rect>? {
        val all = shown(); val panelTop = all.firstOrNull { it.tag == "chat.panel" }?.bounds?.top ?: return null
        return all.filter { "chat.transcript" in it.ancestors && it.text.startsWith("Paragraph ") && it.bounds.height > 0f && it.bounds.bottom <= panelTop }
            .maxByOrNull { it.bounds.bottom }?.let { it.text to it.bounds }
    }
    /** A screenshot under files/rotation, only while the e2e app owns the active window (never another app's screen). */
    private fun shot(name: String) {
        if (runCatching { ins.uiAutomation.rootInActiveWindow?.packageName?.toString() }.getOrNull() != ctx.packageName) { log("no shot $name: the app is not in front"); return }
        val bmp = ins.uiAutomation.takeScreenshot() ?: return
        val dir = java.io.File(ctx.getExternalFilesDir(null), "rotation").apply { mkdirs() }
        java.io.File(dir, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun panelTop(): Float? = shown().firstOrNull { it.tag == "chat.panel" }?.bounds?.top
    private fun line(text: String): Rect? = shown().firstOrNull { "chat.transcript" in it.ancestors && it.text == text }?.bounds
    /** The layout landed: two reads 300 ms apart agree (after the keyboard's slide and the list's follow). */
    private fun settle() {
        Thread.sleep(1_500)
        var last = shown().map { it.bounds }
        repeat(20) { Thread.sleep(300); val now = shown().map { it.bounds }; if (now == last) return; last = now }
    }
    private fun waitFor(what: String, timeoutMs: Long, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { if (runCatching(cond).getOrDefault(false)) return; Thread.sleep(100) }
        error("timed out after $timeoutMs ms waiting for $what; on screen: ${runCatching { onScreen() }.getOrDefault("?")}")
    }
    private fun onScreen(): String = shown().map { it.text }.filter { it.isNotBlank() }.distinct().take(60).joinToString(" | ") { it.take(30) }
    private fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }
    private fun log(s: String) { Log.w("teemoon", "[rotation] $s"); ins.sendStatus(2, android.os.Bundle().apply { putString("rotation", s) }) }

    private companion object { const val HOLD_TOLERANCE_DP = 2f }
}
