package ai.teemoon.app

// android-only: the 1.1.2 proof clips (the project's proof-clip rule), the Android side of
// teemoon-ios teemoonUITests/ProofClipsUITests.swift. Each test drives one user-visible change through the action AND its
// result while the device records itself; tools/proof_clips.sh installs the e2e app, runs one test per call, pulls the
// recording and the tap log, and cuts the clip with private notes.
//
// The recording is started from inside the test (UiAutomation's shell), only once the e2e app is in front, and it ends
// on its own time limit while the test holds the app on screen: on the owner's phone nothing else is ever recorded, and
// no process is killed to stop it. Fake keys and committed fixtures only; nothing here reaches a provider.
//
// The log the host reads, in the app's external files dir (proofclips/<id>.taps.json): every tap as
// {"t": seconds from the recording's start, "x", "y": screen px}, which are the recording's pixels.

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.BootLogReplay
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.DeployLogBinding
import ai.teemoon.confidential.EnclaveGroup
import ai.teemoon.confidential.ImageEntry
import ai.teemoon.confidential.ImageRef
import ai.teemoon.confidential.LauncherIndex
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NearTrustScope
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.PlaintextExposure
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSeedSource
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.core.content.FileProvider
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.TimeZone
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class ProofClipsTest {
    @get:Rule val compose = emptyComposeRule()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private var scenario: ActivityScenario<*>? = null
    private var main: ActivityScenario<MainActivity>? = null
    private var server: FakeSseServer? = null
    private val out = File(ctx.getExternalFilesDir(null), "proofclips").apply { mkdirs() }

    @After fun tearDown() {
        // the AVD's appearance clip flips the system to light; put the night mode back however the test ended
        if (args.getString("restoreNight") != null) shell("cmd uimode night ${args.getString("restoreNight")}")
        scenario?.close(); server?.close()
    }

    // ── the recording and its tap log

    /** One change's recording: started here, ended by its own [limitS] while the test keeps the app on screen. */
    /** [fromLauncher]: the clip starts on the AVD's launcher, before the app opens (incident-sheet), so only its end is checked. */
    private inner class Clip(val id: String, private val limitS: Int, private val leadMs: Long = 1_200, fromLauncher: Boolean = false) {
        private val taps = mutableListOf<String>()
        private val t0: Long
        /** The recording's first frame, ms after [t0]: screenrecord prints "Content area" as its encoder starts (Pixel 10 Pro,
         *  2026-11-28: the first change in the video sat 80 ms after a tap logged against this line). */
        @Volatile private var firstFrameMs = 0L
        private val rawTaps = mutableListOf<Pair<Long, Offset>>()
        /** Stretches the clip leaves out (a relaunch between two halves), ms after [t0]: the host drops them before the cut. */
        private val gaps = mutableListOf<LongArray>()
        fun pause() { gaps += longArrayOf(SystemClock.uptimeMillis() - t0, -1L) }
        fun resume() { gaps.lastOrNull()?.let { it[1] = SystemClock.uptimeMillis() - t0 } }
        private val done = java.util.concurrent.CountDownLatch(1)
        init {
            shell("rm -f /sdcard/proofclip-$id.mp4")
            // screenrecord takes the whole screen: on the owner's phone a notification shade left open over the app was
            // recorded instead of the change, his quick settings and Wi-Fi name included (cd5af5f6, 2026-12-04)
            check(fromLauncher || e2eInFront()) { "the e2e app is not in front before $id's recording: nothing recorded" }
            val pfd = inst.uiAutomation.executeShellCommand("screenrecord --verbose --bit-rate 8000000 --time-limit $limitS /sdcard/proofclip-$id.mp4")
            t0 = SystemClock.uptimeMillis()
            thread(isDaemon = true) {
                ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().useLines { lines ->
                    lines.forEach { val at = SystemClock.uptimeMillis() - t0; if (it.contains("Content area")) firstFrameMs = at; Log.w(TAG, "[clip] $id +$at ms: $it") }
                }
                done.countDown()
            }
            still(leadMs)   // the encoder's first frames (its first at ~+330 ms on the Pixel); the cutter drops a still lead-in
        }
        fun log(p: Offset) {
            val at = SystemClock.uptimeMillis() - t0
            rawTaps += at to p
            Log.w(TAG, "[clip] TAP $id ${at / 1000.0} ${p.x} ${p.y}")
        }
        /** Holds the app on screen until the recording ends, then writes the tap log. */
        fun finish() {
            val left = limitS * 1000L - (SystemClock.uptimeMillis() - t0)
            Log.w(TAG, "[clip] $id acted for ${(SystemClock.uptimeMillis() - t0) / 1000.0} s; holding ${left / 1000.0} s for the limit")
            assertTrue("the recording of $id never ended", done.await(left + 8_000, java.util.concurrent.TimeUnit.MILLISECONDS))
            check(e2eInFront()) { "the e2e app was not in front when $id's recording ended: the clip is not kept" }
            for ((at, p) in rawTaps) taps += "{\"t\": ${String.format(java.util.Locale.US, "%.3f", (at - firstFrameMs) / 1000.0)}, \"x\": ${p.x.toInt()}, \"y\": ${p.y.toInt()}}"
            Log.w(TAG, "[clip] $id first frame at +$firstFrameMs ms")
            File(out, "$id.taps.json").writeText("[" + taps.joinToString(",\n ") + "]\n")
            File(out, "$id.gaps.json").writeText("[" + gaps.filter { it[1] > it[0] }.joinToString(", ") { g -> "[" + g.joinToString(", ") { String.format(java.util.Locale.US, "%.3f", (it - firstFrameMs) / 1000.0) } + "]" } + "]\n")
            Log.w(TAG, "[clip] $id done, ${taps.size} taps")
        }
    }

    /** The e2e app's window has input focus and its activity is the top resumed one (SmokeTourTest's check): a shade, a
     *  dialog or another app over it fails this. */
    private fun e2eInFront(): Boolean {
        val pkg = ctx.packageName
        val active = runCatching { inst.uiAutomation.rootInActiveWindow?.packageName?.toString() }.getOrNull()
        val resumed = shell("dumpsys activity activities").lineSequence().firstOrNull { it.contains("topResumedActivity") || it.contains("mResumedActivity") }.orEmpty()
        return active == pkg && resumed.contains(" $pkg/")
    }

    private fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd)).bufferedReader().readText()

    // ── finding and tapping, by the same labels and tags a person reads

    /**
     * Real time, real frames (FollowContractTest's pump): with the test clock advancing on its own, every waitForIdle ran the
     * app's animations to their end at once, and the recording showed the jump's glide as one frame (2026-11-28). From the
     * launch on, the clock is stepped with the wall clock, so what is recorded is what a person sees.
     */
    private var manualClock = false
    private fun still(ms: Long) {
        if (!manualClock) { Thread.sleep(ms); return }
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) { compose.mainClock.advanceTimeBy(16); Thread.sleep(16) }
    }
    private fun realTime() { compose.mainClock.autoAdvance = false; manualClock = true }
    private fun until(ms: Long, cond: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + ms
        while (!cond()) { if (SystemClock.uptimeMillis() > end) return false; still(50) }
        return true
    }
    private fun matcher(label: String, substring: Boolean = false) = hasText(label, substring = substring) or hasContentDescription(label, substring = substring)
    private fun nodes(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = false).fetchSemanticsNodes()
    private fun exists(m: SemanticsMatcher) = nodes(m).isNotEmpty()
    /** A row's children (its badge, its title) are in the UNMERGED tree only: the row merges them into one node (the dump below walks that tree). */
    private fun existsUnmerged(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(m: SemanticsMatcher, why: String, ms: Long = 20_000, unmerged: Boolean = false) {
        val ok = until(ms) { if (unmerged) existsUnmerged(m) else exists(m) }
        if (!ok) { dumpTree(why); error("$why (waited $ms ms)") }
    }
    private fun center(n: SemanticsNode): Offset {
        val p = runCatching { n.layoutInfo.coordinates.positionOnScreen() }.getOrNull()
        val b = n.boundsInWindow
        return if (p != null && p.x.isFinite()) Offset(p.x + b.width / 2, p.y + b.height / 2) else b.center
    }
    /** Logs the node's centre on [clip], then clicks it. */
    private fun tap(clip: Clip?, m: SemanticsMatcher, why: String, index: Int = 0, settle: Long = 700) {
        waitFor(m, why)
        val node = compose.onAllNodes(m)[index]
        clip?.log(center(node.fetchSemanticsNode()))
        node.performClick(); still(settle)
    }
    private fun tapLabel(clip: Clip?, label: String, index: Int = 0, settle: Long = 700, substring: Boolean = false) = tap(clip, matcher(label, substring), "no \"$label\" on screen", index, settle)
    private fun tapTag(clip: Clip?, tag: String, settle: Long = 700) = tap(clip, hasTestTag(tag), "no node tagged $tag", settle = settle)

    /** The semantics tree on a miss, so a run that failed says what WAS on screen. */
    private fun dumpTree(why: String) {
        val sb = StringBuilder("[clip] TREE at \"$why\":\n")
        fun walk(n: SemanticsNode, depth: Int) {
            val c = n.config
            val text = c.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: c.getOrNull(SemanticsProperties.EditableText)?.text ?: ""
            val desc = c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") ?: ""
            val tag = c.getOrNull(SemanticsProperties.TestTag) ?: ""
            if (text.isNotEmpty() || desc.isNotEmpty() || tag.isNotEmpty()) sb.append("  ".repeat(depth)).append("text='$text' desc='$desc' tag='$tag' at ${n.boundsInWindow}\n")
            n.children.forEach { walk(it, depth + 1) }
        }
        runCatching { compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach { walk(it, 0) } }
        sb.lines().chunked(40).forEach { Log.w(TAG, it.joinToString("\n")) }
    }

    /** Mean brightness of the screen now, 0 (black) to 1 (white). */
    private fun brightness(): Float {
        val bmp = (1..4).firstNotNullOfOrNull { inst.uiAutomation.takeScreenshot() ?: run { still(300); null } } ?: return 0.5f
        val s = Bitmap.createScaledBitmap(bmp, 16, 32, true)
        var sum = 0L
        for (y in 0 until s.height) for (x in 0 until s.width) { val c = s.getPixel(x, y); sum += (c shr 16 and 0xff) + (c shr 8 and 0xff) + (c and 0xff) }
        return sum / (s.width * s.height * 3f * 255f)
    }
    private fun waitForScreen(light: Boolean, why: String, ms: Long = 8_000) {
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) { if ((brightness() > 0.5f) == light) return; still(150) }
        error("$why (brightness ${brightness()})")
    }
    /** Orange pixels inside the node's bounds on screen now: the incident's lock is the title's only orange. */
    private fun orangePixels(n: SemanticsNode): Int {
        val bmp = inst.uiAutomation.takeScreenshot() ?: return -1
        val p = runCatching { n.layoutInfo.coordinates.positionOnScreen() }.getOrNull() ?: return -1
        val b = n.boundsInWindow
        var count = 0
        for (y in p.y.toInt().coerceAtLeast(0) until (p.y + b.height).toInt().coerceAtMost(bmp.height))
            for (x in p.x.toInt().coerceAtLeast(0) until (p.x + b.width).toInt().coerceAtMost(bmp.width)) {
                val c = bmp.getPixel(x, y); val r = c shr 16 and 0xff; val g = c shr 8 and 0xff; val bl = c and 0xff
                // orange, bright or under the sheet's scrim (the lock reads ~#6E3210 behind it): red well over blue, green between
                if (r > 80 && r - bl > 50 && g * 100 in r * 30..r * 75 && bl * 100 < r * 35) count++
            }
        return count
    }

    // ── launching the app

    private fun launch(vararg extras: Pair<String, Any>, waitComposer: Boolean = true) {
        val intent = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(UiTestSeeding.EXTRA_FLAG, true)
            putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)
            putExtra(UiTestSeeding.EXTRA_NO_BRAVE_KEY, true)
            extras.forEach { (k, v) -> when (v) { is String -> putExtra(k, v); is Boolean -> putExtra(k, v); is Int -> putExtra(k, v); else -> error(k) } }
        }
        scenario = ActivityScenario.launch<MainActivity>(intent).also { main = it }
        realTime()
        if (waitComposer) { waitFor(hasTestTag("chat.composer"), "the chat did not open"); still(2_500) }   // the seeding runs off the main thread
    }
    private fun fakeServer(s: FakeSseServer): String { server = s; return s.baseUrl }

    // ── 1 appearance-mode

    /**
     * Settings → appearance → mode: light turns the screen light, dark turns it dark, automatic follows the phone. On the
     * AVD (`-e systemFlip true`, the host pins the system dark first) the system then flips to light and automatic follows.
     */
    @Test fun appearanceMode() {
        val flip = args.getString("systemFlip") == "true"
        val url = fakeServer(FakeSseServer(lines = 2, delayMs = 10))
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to url, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_LONG_THREAD to 12)
        tapLabel(null, "chats"); tapLabel(null, "long thread", substring = true); still(1_000)
        tapLabel(null, "settings"); tapLabel(null, "appearance")
        waitFor(matcher("mode"), "appearance has no mode row")
        val systemDark = shell("cmd uimode night").contains("yes")
        val clip = Clip("appearance-mode", if (flip) 22 else 18)
        still(800)
        tapLabel(clip, "mode")
        // the side opposite the phone first, so every pick changes the screen
        val order = if (systemDark) listOf("light", "dark") else listOf("dark", "light")
        for (mode in order) {
            if (!exists(matcher(mode))) tapLabel(clip, "mode")   // a pick that pops back to the appearance page
            tapLabel(clip, mode, settle = 300)
            waitForScreen(light = mode == "light", "$mode did not turn the screen $mode")
            still(1_000)
        }
        if (!exists(matcher("automatic"))) tapLabel(clip, "mode")
        tapLabel(clip, "automatic", settle = 300)
        waitForScreen(light = !systemDark, "automatic did not follow the phone")
        still(1_000)
        if (flip) {
            shell("cmd uimode night no")
            waitForScreen(light = true, "automatic did not follow the system to light", 10_000)
            still(1_600)
        }
        clip.finish()
    }

    // ── 2 jump-to-latest

    /** The empty chat has no button; the long chat a screen back shows it; its tap rides to the end and it goes. */
    @Test fun jumpToLatest() {
        val url = fakeServer(FakeSseServer(lines = 2, delayMs = 10))
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to url, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_LONG_THREAD to 40)
        // the launch may land on the long chat; the clip starts from an empty one, as iOS's does
        tapLabel(null, "chats"); tapLabel(null, "new chat"); still(1_200)
        // the jump is the theme's character where the theme has one (it reads "jump to latest" only while a jump is available), the
        // chevron button where it has none: the clip was written before the character and looked for the button only
        val jump = hasTestTag("chat.jumpToLatest") or (hasTestTag("chat.jumpCharacter") and hasContentDescription(JUMP_TO_LATEST_LABEL))
        val clip = Clip("jump-to-latest", 20)
        still(800)
        assertFalse("an empty chat shows the jump button", exists(jump))
        tapLabel(clip, "chats")
        tapLabel(clip, "long thread", settle = 1_200, substring = true)
        waitFor(hasTestTag("chat.transcript"), "the long chat did not open")
        assertFalse("the button shows at the end of the chat", exists(jump))
        for (i in 0 until 3) {
            if (exists(jump)) break
            val t = compose.onAllNodesWithTag("chat.transcript")[0]
            val n = t.fetchSemanticsNode()
            val c = center(n)
            clip.log(Offset(c.x, c.y - n.boundsInWindow.height * 0.15f))
            t.performTouchInput { swipeDown(startY = top + height * 0.35f, endY = top + height * 0.85f, durationMillis = 250) }
            still(700)
        }
        waitFor(jump, "no jump button a screen back from the end", 5_000)
        still(900)
        tapTag(clip, if (exists(hasTestTag("chat.jumpToLatest"))) "chat.jumpToLatest" else "chat.jumpCharacter", settle = 300)
        assertTrue("timed out: !exists(jump)", until(6_000) { !exists(jump) })
        still(1_200)
        clip.finish()
    }

    // ── 2b follow-debug-card

    /**
     * The follow ends on the developer card (the maintainer on the Pixel, line/112 c3b860db: "Android near ai doesnt scroll to end of
     * generation incl debug panel"; FollowDebugCardTest on the JVM). Developer mode on, a stand-in named near.ai on the fake
     * SSE server (committed fixture, fake key, nothing leaves the phone): a send, the reply streams past a screen, the card lands
     * under it — and its bottom rests on the composer, followed there. ≤ 10 s.
     */
    @Test fun followDebugCard() {
        val url = fakeServer(FakeSseServer(lines = 10, delayMs = 25))
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to url, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_LOCAL_NAME to "near.ai",
            UiTestSeeding.EXTRA_DEVELOPER to true)
        compose.onAllNodesWithTag("chat.composer")[0].performTextInput("how is the reply sealed?"); still(300)
        val clip = Clip("follow-debug-card", 10)
        tapTag(clip, "chat.send", settle = 300)
        assertTrue("the turn did not end", until(8_000) { existsUnmerged(hasTestTag("chat.debugCard")) && !exists(hasTestTag("chat.stop")) })
        still(1_500)
        val card = compose.onAllNodesWithTag("chat.debugCard", useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }
        val chromeTop = (compose.onAllNodesWithTag("chat.jumpCharacter").fetchSemanticsNodes() + compose.onAllNodesWithTag("chat.composer").fetchSemanticsNodes())
            .minOf { it.boundsInRoot.top }
        val gapDp = (chromeTop - card) / ctx.resources.displayMetrics.density
        assertTrue("the card's bottom stands ${gapDp} dp above the composer's chrome (cut off below 0, a band above 48)", gapDp in -8f..48f)
        clip.finish()
    }

    // ── 2c idle-rest

    /**
     * Rest when idle (the maintainer 2026-12-07, "Ok stop bobbing after a bit"; adc3d362, port of iOS + de1e7d34; iOS clip
     * private notes): shiba dark, an empty chat, the keyboard down. A tap on the character wakes
     * it and it bobs; with nothing else touched it finishes its cycle on its seat ~4.8 s later and stays still; a second tap
     * wakes it and the bob starts again from the seat. The stillness is checked on the screen (the character's box, two
     * screenshots apart); the wake is read from the recording. Fake local endpoint, nothing is sent. ≤ 11 s recorded.
     *
     * Since #13 (pm 2026-12-12) a tap at the end of a chat opens the theme row, so the wakes are taps where the jump to
     * latest is offered: a seeded 6-turn thread scrolled up (the jump), the first tap jumps to the end and wakes it; once
     * the rest is read the thread is scrolled up again (the jump offered again, itself activity) and the second tap jumps.
     */
    @Test fun idleRest() {
        val url = fakeServer(FakeSseServer(lines = 2, delayMs = 10))
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to url, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_LONG_THREAD to 6)
        pickLook(ThemeId.SHIBA, AppAppearanceMode.DARK); still(800)
        waitFor(hasTestTag("chat.jumpCharacter"), "no character in shiba's chat")
        // an empty chat opens with the composer focused: put the keyboard down (charSize's way), the character on its seat
        if (imeShown()) main?.onActivity { a -> androidx.core.view.WindowCompat.getInsetsController(a.window, a.window.decorView).hide(androidx.core.view.WindowInsetsCompat.Type.ime()) }
        check(until(5_000) { !imeShown() }) { "the keyboard did not go down" }
        still(1_200)
        // away from the end, so a tap on the character is the jump (at the end it opens the theme row, #13)
        val transcript = compose.onAllNodes(hasTestTag("chat.transcript"))[0]
        fun away() = transcript.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -600f * ctx.resources.displayMetrics.density) }
        away(); still(1_200)
        val target = compose.onAllNodesWithTag("chat.jumpCharacter")[0]
        fun offersJump() = target.fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)?.firstOrNull() == JUMP_TO_LATEST_LABEL
        check(offersJump()) { "the jump is not offered after scrolling up: the tap would open the theme row" }
        val box = target.fetchSemanticsNode().let { n ->
            val p = runCatching { n.layoutInfo.coordinates.positionOnScreen() }.getOrNull() ?: n.boundsInWindow.topLeft
            android.graphics.Rect(p.x.toInt(), p.y.toInt(), (p.x + n.size.width).toInt(), (p.y + n.size.height).toInt()) }
        fun crop(): IntArray {
            val bmp = inst.uiAutomation.takeScreenshot() ?: error("no screenshot")
            val r = android.graphics.Rect(box).apply { intersect(0, 0, bmp.width, bmp.height) }
            return IntArray(r.width() * r.height()).also { bmp.getPixels(it, 0, r.width(), r.left, r.top, r.width(), r.height()) }
        }
        fun changed(a: IntArray, b: IntArray) = a.indices.count { a[it] != b[it] }
        fun wakeTap(clip: Clip) {
            clip.log(center(target.fetchSemanticsNode()))
            target.performTouchInput { click(center) }
        }
        // the clock by the wall clock: still() steps 16 ms per loop that takes longer than 16 ms, so the app's 4.8 s ran ~6.5 s
        // and the bob slowed with it; here the test clock catches up with the real time, in whole frames (screenshots included)
        var last = SystemClock.uptimeMillis()
        fun pump(ms: Long) {
            val end = SystemClock.uptimeMillis() + ms
            // whole frames only: advanceTimeBy rounds a step up to the next 16 ms frame, so 8 ms steps ran the bob 1.4x fast
            while (true) { val n = SystemClock.uptimeMillis(); val f = (n - last) / 16 * 16; if (f > 0) { compose.mainClock.advanceTimeBy(f); last += f }; if (n >= end) break; Thread.sleep(4) }
        }
        // start from rest, so the first tap starts the bob from its seat and the rest is due exactly 4.8 s later (a tap while
        // it moves keeps the phase: the rest would land anywhere from 4 to 6.4 s after it)
        last = SystemClock.uptimeMillis()
        check((0 until 12).any { pump(800); val a = crop(); pump(400); changed(a, crop()) == 0 }) { "the character never came to rest before the clip" }
        val clip = Clip("idle-rest", 11, leadMs = 600)
        last = SystemClock.uptimeMillis()
        wakeTap(clip); val woke = SystemClock.uptimeMillis()   // ~0.4 s into the video: awake, bobbing from the seat
        pump(5_400)                                            // rests 4.8 s after the tap, on its seat
        val restA = crop(); pump(500); val restB = crop(); pump(0)
        val moved = changed(restA, restB)
        Log.w(TAG, "[clip] idle-rest: $moved px changed between ${(SystemClock.uptimeMillis() - woke - 500) / 1000.0} s and +0.5 s after the wake")
        away(); pump(1_200)                                    // the jump offered again (itself activity)
        check(offersJump()) { "the jump is not offered for the second tap" }
        wakeTap(clip)                                          // ~7.7 s: the jump again, the character awake
        pump(2_000)
        clip.finish()
        assertTrue("the character moved $moved px while it should rest", moved == 0)
    }

    // ── 2a composer-edge

    /**
     * The composer edge (the maintainer 2026-12-04; iOS ComposerEdgeClipUITests, 6aa2bc9f): a seeded long chat dragged slowly (90 dp/s, as iOS's
     * 90 pt/s) so its text passes under the composer into the margin below it: fully sharp down to the panel's top, a plain 2 dp blur
     * from there (Android 12+; the page's ground, half over the margin, on 10-11), the character sharp in front. Real frames; a 9 s recording (the proof-clip rule is 10 s), a 0.5 s lead-in. Seeded thread on
     * the fake local endpoint, nothing leaves the phone; the e2e app only. The Pixel runs the dark pass the app sets; iOS's clip
     * also runs a light pass, and the tour check (SmokeTourTest.composerEdgeSharp) holds every theme, light and dark (teemoon's passes and each theme's guards).
     */
    @Test fun composerEdge() {
        val url = fakeServer(FakeSseServer(lines = 2, delayMs = 10))
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to url, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_LONG_THREAD to 6)
        // the moon theme (teemoon), the one iOS's clip shows beside it: its character peeks from behind the glass panel, hidden below its top edge
        (ctx.applicationContext as TeemoonApplication).state?.settings?.appTheme = ThemeId.TEEMOON; still(800)
        tapLabel(null, "chats"); tapLabel(null, "long thread", substring = true); still(1_200)
        waitFor(hasTestTag("chat.transcript"), "the long chat did not open")
        val clip = Clip("composer-edge", 9, leadMs = 500)
        still(300)
        // a slow drag down at 90 dp/s: the text above the composer slides down past its edge, under the panel, into the margin below it
        val density = ctx.resources.displayMetrics.density
        fun slowMs(fromY: Float, toY: Float) = (kotlin.math.abs(toY - fromY) / density / 90f * 1_000f).toLong()
        run {
            val t = compose.onAllNodesWithTag("chat.transcript")[0]
            val n = t.fetchSemanticsNode()
            val c = center(n)
            clip.log(Offset(c.x - 40f, c.y + n.boundsInWindow.height * 0.1f))
            val h = n.boundsInWindow.height
            t.performTouchInput { swipeDown(startY = top + height * 0.3f, endY = top + height * 0.3f + h * 0.28f, durationMillis = slowMs(0f, h * 0.28f)) }
            still(900)
        }
        // and back up: the text climbs out from under it, sharp again above the panel
        val t = compose.onAllNodesWithTag("chat.transcript")[0]
        val n = t.fetchSemanticsNode()
        clip.log(center(n))
        val h = n.boundsInWindow.height
        t.performTouchInput { swipeUp(startY = top + height * 0.3f + h * 0.28f, endY = top + height * 0.3f, durationMillis = slowMs(0f, h * 0.28f)) }
        still(1_000)
        clip.finish()
    }

    // ── 2a title-edge

    /**
     * The chat's title pill and soft top edge (TitlePill.kt, TitleEdge.kt; iOS, the maintainer 2026-12-05 "Good"): the long thread in nap cat
     * light, dragged slowly so its text slides down out from under the title bar: it is blurred behind the pills and runs out to sharp ~46 dp below them,
     * with no band edge and no cut line. About 4 s of drag (3.4 s, 0.4 s lead-in). Seeded thread on the fake local endpoint; the e2e app only.
     */
    @Test fun titleEdge() {
        val url = fakeServer(FakeSseServer(lines = 2, delayMs = 10))
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to url, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_LONG_THREAD to 6)
        pickLook(ThemeId.NAP_CAT, AppAppearanceMode.LIGHT)
        tapLabel(null, "chats"); tapLabel(null, "long thread", substring = true); still(1_200)
        waitFor(hasTestTag("chat.transcript"), "the long chat did not open")
        val t = compose.onAllNodesWithTag("chat.transcript")[0]
        val n = t.fetchSemanticsNode(); val h = n.boundsInWindow.height
        // the chat opens at its end: to the top (a question, then a reply of 8 lines), so the drag up brings that reply's text under the bar
        t.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -1_000_000f) }; still(600)
        val clip = Clip("title-edge", 5, leadMs = 400)
        val density = ctx.resources.displayMetrics.density
        // a slow drag UP (the content climbs under the bar) at ~65 dp/s for 1.8 s, then back DOWN (it comes out from under it): the finger moves a
        // frame at a time on the wall clock (the compose test clock runs a swipe's whole duration at once, and the recording saw a flash)
        val travel = 120f * density
        fun slowDrag(dy: Float, ms: Long) {
            val steps = (ms / 16).toInt().coerceAtLeast(1)
            t.performTouchInput { down(Offset(width / 2f, height * 0.5f - dy / 2f)) }
            repeat(steps) { t.performTouchInput { moveBy(Offset(0f, dy / steps)) }; still(16) }
            t.performTouchInput { up() }
        }
        clip.log(Offset(n.boundsInWindow.center.x, n.boundsInWindow.top + h * 0.5f))
        slowDrag(-travel, 1_800)
        still(150)
        clip.log(Offset(n.boundsInWindow.center.x, n.boundsInWindow.top + h * 0.5f))
        slowDrag(travel, 1_600)
        still(300)
        clip.finish()
    }

    // ── 2a' sheet-ground

    /**
     * A sheet carries its own ground and pattern (the maintainer via pm 2026-12-09: "Ios actually looks like a sheet is pulled but android
     * doesnt"): slow sloth dark, the where sheet opened at its half detent, then dragged slowly by its top from half to full and back,
     * so the sheet's dots ride up with it while the chat's stay put behind. Real frames, a 9 s recording. The e2e app only; nothing
     * is sent.
     */
    @Test fun sheetGround() {
        launch()
        pickLook(ThemeId.SLOW_SLOTH, AppAppearanceMode.DARK)   // iOS's reference clip is slow sloth dark (21860bd4)
        tapTag(null, "chat.whereChip", settle = 1_200)
        waitFor(hasTestTag("sheet"), "the where sheet did not open")
        val clip = Clip("sheet-ground", 9, leadMs = 500)
        still(300)
        val density = ctx.resources.displayMetrics.density
        val sheet = compose.onAllNodesWithTag("sheet")[0]
        val screenH = sheet.fetchSemanticsNode().boundsInRoot.bottom.coerceAtLeast(1f)
        // a slow drag on the grabber's strip, 10 dp under the sheet's top edge (the sheet's own drag, never a list scroll): the
        // finger moves a frame at a time on the wall clock, then holds still before it lifts, so there is no fling
        fun slowDrag(dy: Float, ms: Long) {
            val b = compose.onAllNodesWithTag("sheet")[0].fetchSemanticsNode().boundsInWindow
            val at = Offset(b.center.x, b.top + 10f * density)
            clip.log(at)
            // 30 steps: each injected move costs ~50 ms on the AVD, so a step per frame took 7 s for a 2.2 s drag (the first take)
            val steps = 30; val pause = (ms / steps - 50).coerceAtLeast(16)
            sheet.performTouchInput { down(Offset(width / 2f, 10f * density)) }
            repeat(steps) { sheet.performTouchInput { moveBy(Offset(0f, dy / steps)) }; still(pause) }
            still(250)
            sheet.performTouchInput { up() }
        }
        val travel = (SheetDetents.WHERE - SheetDetents.LARGE) * screenH
        slowDrag(-travel, 2_200)   // half → full: the sheet's dots ride up with it
        still(900)
        slowDrag(travel, 2_000)    // and back to half
        still(600)
        clip.finish()
    }

    /**
     * The stills for the crops and the row profile (not a clip): the same chat in nap cat light and teemoon dark, the transcript scrolled down in 6 dp steps
     * from the end of a reply's text, one screenshot after each (UiAutomation: the whole screen, status bar included), saved to proofclips/titleedge/. The
     * title pill's rows and the status bar's height go to bounds.txt, in screen px, for tools/title_edge_profile.py. The e2e app only; nothing is tapped
     * outside it, and no key is pressed.
     */
    @Test fun titleEdgeStills() {
        val url = fakeServer(FakeSseServer(lines = 2, delayMs = 10))
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to url, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_LONG_THREAD to 6)
        val dir = File(out, "titleedge").apply { mkdirs() }
        val bounds = StringBuilder()
        for ((theme, mode, name) in listOf(Triple(ThemeId.NAP_CAT, AppAppearanceMode.LIGHT, "napCat-light"), Triple(ThemeId.TEEMOON, AppAppearanceMode.DARK, "teemoon-dark"))) {
            pickLook(theme, mode); still(800)
            if (!exists(hasTestTag("chat.transcript"))) { tapLabel(null, "chats"); tapLabel(null, "long thread", substring = true); still(1_200) }
            waitFor(hasTestTag("chat.transcript"), "the long chat did not open")
            val t = compose.onAllNodesWithTag("chat.transcript")[0]
            val density = ctx.resources.displayMetrics.density
            // the long thread's top is a question, then a reply of 8 lines: scrolled ~190 dp from it the reply's lines are under the bar, and each step
            // below drags them 6 dp down and out from under it (a scroll by the action, not a drag: a drag under the touch slop moves nothing)
            fun scrollBy(dp: Float) = t.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, dp * density) }
            scrollBy(-1_000_000f); still(500)   // the chat opens at its end: to the top first
            scrollBy(190f); still(900)
            for (i in 0 until 40) {
                check(until(4_000) { e2eInFront() }) { "the e2e app is not in front: no more stills" }
                val pill = compose.onAllNodesWithTag("chat.titleBlock").fetchSemanticsNodes().firstOrNull()
                val shot = inst.uiAutomation.takeScreenshot()
                if (shot != null) File(dir, "$name-$i.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                if (i == 0 && pill != null) { val p = center(pill); val b = pill.boundsInWindow
                    bounds.append("$name pillsTopPx=${(p.y - b.height / 2).toInt()} pillsBottomPx=${(p.y + b.height / 2).toInt()} width=${shot?.width} height=${shot?.height} density=$density\n") }
                scrollBy(-6f); still(350)
            }
        }
        File(dir, "bounds.txt").writeText(bounds.toString())
    }

    /**
     * The top edge mid-scroll (fix/120-title-edge-rect, the maintainer 2026-12-06 on the Pixel: a hard-edged rectangle behind the pills and the line under them cut in
     * half, in shiba dark): stills for the crops, not a clip. The long thread in shiba dark, teemoon dark and nap cat light, scrolled from ~190 dp below its
     * top through the edge in 6 dp steps (a scroll by the action), one whole-screen screenshot after each, to proofclips/titleedgerect/<look>-<i>.png, and
     * each still's read (TitleEdgeShape: the top and side steps, the slice, line 1's sharpness, where the text is sharp from) to reads.txt. The e2e app only;
     * nothing is tapped outside it, and no key is pressed. tools/proof_clips.sh title-edge-rect.
     */
    @Test fun titleEdgeRectStills() {
        val url = fakeServer(FakeSseServer(lines = 2, delayMs = 10))
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to url, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_LONG_THREAD to 6)
        val dir = File(out, "titleedgerect").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val reads = StringBuilder()
        for ((theme, mode, name) in listOf(Triple(ThemeId.SHIBA, AppAppearanceMode.DARK, "shiba-dark"), Triple(ThemeId.TEEMOON, AppAppearanceMode.DARK, "teemoon-dark"),
                Triple(ThemeId.NAP_CAT, AppAppearanceMode.LIGHT, "napCat-light"))) {
            pickLook(theme, mode); still(800)
            if (!exists(hasTestTag("chat.transcript"))) { tapLabel(null, "chats"); tapLabel(null, "long thread", substring = true); still(1_200) }
            waitFor(hasTestTag("chat.transcript"), "the long chat did not open")
            val t = compose.onAllNodesWithTag("chat.transcript")[0]
            val density = ctx.resources.displayMetrics.density
            fun scrollBy(dp: Float) = t.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, dp * density) }
            scrollBy(-1_000_000f); still(500)
            scrollBy(190f); still(900)
            for (i in 0 until 16) {
                check(until(4_000) { e2eInFront() }) { "the e2e app is not in front: no more stills" }
                val shot = inst.uiAutomation.takeScreenshot() ?: error("no screenshot at $name-$i")
                File(dir, "$name-$i.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                val bar = compose.onAllNodes(hasTestTag("chat.titleBar")).fetchSemanticsNodes().first().boundsInWindow
                val pills = compose.onAllNodes(androidx.compose.ui.test.hasClickAction() and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("chat.titleBar"))).fetchSemanticsNodes()
                    .map { it.boundsInWindow }.filter { it.height > 20 * density && it.top < bar.bottom }
                if (pills.isNotEmpty()) {
                    val g = TitleEdgeShape.Geometry(bar.top.toInt(), pills.minOf { it.top }.toInt(), pills.maxOf { it.bottom }.toInt(), pills.map { it.left.toInt()..it.right.toInt() },
                        density, (12 * density).toInt(), shot.width - (12 * density).toInt())
                    reads.append("$name-$i hostTop=${g.hostTop} pills=${g.pillsTop}..${g.pillsBottom} ${TitleEdgeShape.read(shot, g)}\n")
                }
                scrollBy(-6f); still(400)
            }
        }
        File(dir, "reads.txt").writeText(reads.toString())
    }

    /**
     * The strip under the composer (the maintainer via pm 2026-12-05, "Match" Claude iOS's faint, heavily blurred strip): stills for the crops and the
     * strip's numbers (tools/strip_measure.py), not a clip. The long thread (its plain replies ending on an underlined link) in teemoon light
     * and dark, scrolled up from its end so text runs under the panel, then down in 20 dp steps (a scroll by the action), one whole-screen
     * screenshot after each, to proofclips/strip/<mode>-<i>.png; a line seen sharp above the panel in one still is in the strip a few stills
     * later, which is how the measure fits the blur. The panel's and the title's rows (screen px) go to bounds.txt. The e2e app only; nothing
     * is tapped outside it, and no key is pressed.
     */
    @Test fun stripStills() {
        val url = fakeServer(FakeSseServer(lines = 2, delayMs = 10))
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to url, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_LONG_THREAD to 8, UiTestSeeding.EXTRA_LONG_THREAD_LINKS to true)
        val dir = File(out, "strip").apply { mkdirs() }
        val bounds = StringBuilder()
        for ((mode, name) in listOf(AppAppearanceMode.LIGHT to "light", AppAppearanceMode.DARK to "dark")) {
            pickLook(ThemeId.TEEMOON, mode); still(800)
            if (!exists(hasTestTag("chat.transcript"))) { tapLabel(null, "chats"); tapLabel(null, "long thread", substring = true); still(1_200) }
            waitFor(hasTestTag("chat.transcript"), "the long chat did not open")
            val t = compose.onAllNodesWithTag("chat.transcript")[0]
            val density = ctx.resources.displayMetrics.density
            fun scrollBy(dp: Float) = t.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, dp * density) }
            scrollBy(1_000_000f); still(600)   // to the end, then up so the text runs on under the panel
            scrollBy(-420f); still(900)
            for (i in 0 until 12) {
                check(until(4_000) { e2eInFront() }) { "the e2e app is not in front: no more stills" }
                val shot = inst.uiAutomation.takeScreenshot()
                if (shot != null) File(dir, "$name-$i.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                if (i == 0) {
                    val panel = compose.onAllNodesWithTag("chat.panel", useUnmergedTree = true).fetchSemanticsNodes().first().boundsInWindow
                    val title = compose.onAllNodesWithTag("chat.titleBlock").fetchSemanticsNodes().firstOrNull()?.boundsInWindow
                    bounds.append("$name panelTopPx=${panel.top.toInt()} panelBottomPx=${panel.bottom.toInt()} panelLeftPx=${panel.left.toInt()} panelRightPx=${panel.right.toInt()} titleBottomPx=${title?.bottom?.toInt() ?: 0} width=${shot?.width} height=${shot?.height} density=$density stepPx=${(20 * density).toInt()}\n")
                }
                scrollBy(-20f); still(400)
            }
        }
        File(dir, "bounds.txt").writeText(bounds.toString())
    }

    /**
     * The character at one size everywhere (pm 2026-12-05, after the maintainer: "the moon icon (and perhaps others) is still oversized
     * when the keyboard is showing"): stills, not a clip. Every shown theme, light and dark, on an empty chat, the keyboard
     * down then up (a tap on the composer; down again through the insets controller, never system back), one whole-screen
     * screenshot each, to proofclips/charsize/<theme>-<mode>-<down|up>.png; the character's laid-out box (screen px) for each
     * goes to bounds.txt. The e2e app only, a fake local endpoint: nothing is sent.
     */
    @Test fun charSize() {
        val url = fakeServer(FakeSseServer(lines = 2, delayMs = 10))
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to url, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model")
        val dir = File(out, "charsize").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val bounds = StringBuilder()
        fun art(): String = (compose.onAllNodesWithTag("chat.jumpCharacter.art", useUnmergedTree = true).fetchSemanticsNodes() +
            compose.onAllNodesWithTag("theme.mascot", useUnmergedTree = true).fetchSemanticsNodes()).firstOrNull()?.let { n ->
                val p = runCatching { n.layoutInfo.coordinates.positionOnScreen() }.getOrNull()
                "x=${p?.x?.toInt()} y=${p?.y?.toInt()} w=${n.size.width} h=${n.size.height}" } ?: "none"
        fun keyboard(up: Boolean) {
            if (up) { if (!imeShown()) compose.onAllNodes(hasTestTag("chat.composer"))[0].performClick() }
            else main?.onActivity { a -> androidx.core.view.WindowCompat.getInsetsController(a.window, a.window.decorView).hide(androidx.core.view.WindowInsetsCompat.Type.ime()) }
            check(until(5_000) { imeShown() == up }) { "the keyboard did not go ${if (up) "up" else "down"}" }
            still(1_200)   // the keyboard's slide and the composer's lift land
        }
        for (theme in Themes.all) for (mode in listOf(AppAppearanceMode.LIGHT, AppAppearanceMode.DARK)) {
            pickLook(theme.id, mode); still(800)
            waitFor(hasTestTag("chat.composer"), "the empty chat did not stay open")
            for (up in listOf(false, true)) {
                keyboard(up)
                check(until(4_000) { e2eInFront() }) { "the e2e app is not in front: no more stills" }
                val name = "${theme.id.stored}-${mode.name.lowercase()}-${if (up) "up" else "down"}"
                val shot = inst.uiAutomation.takeScreenshot() ?: error("no screenshot at $name")
                File(dir, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bounds.append("$name ${art()}\n")
            }
            keyboard(false)
        }
        File(dir, "bounds.txt").writeText(bounds.toString())
        Log.w(TAG, "[clip] charsize: ${bounds.lines().count { it.isNotBlank() }} stills")
    }

    private fun pickLook(theme: ThemeId, mode: AppAppearanceMode) {
        val settings = (ctx.applicationContext as TeemoonApplication).state?.settings ?: error("no settings")
        settings.appTheme = theme; settings.appAppearanceMode = mode; still(900)
    }

    // ── 2b row-picker

    /**
     * The theme row (ThemeRow.kt, the maintainer's pick 2026-12-03): long-press the character, the row pops up along the composer;
     * slide across three slots (each hops, the chat re-themes); lift on the third (the double hop, home, kept); then
     * long-press again and lift on the start (nothing changes). Real frames, the finger in four parts so each is recorded
     * as a person sees it. A seeded chat on the fake local endpoint: nothing leaves the phone.
     */
    @Test fun rowPicker() {
        val url = fakeServer(FakeSseServer(lines = 2, delayMs = 10))
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to url, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_LONG_THREAD to 6)
        tapLabel(null, "chats"); tapLabel(null, "long thread", substring = true); still(1_200)
        val app = ctx.applicationContext as TeemoonApplication
        val all = Themes.all
        val target = hasTestTag("chat.jumpCharacter")
        waitFor(target, "no jump character in the chat")
        val start = all.indexOfFirst { it.id == app.state?.settings?.appTheme }.coerceAtLeast(0)
        // three slots to the left of the seat, ending on the one kept
        val path = listOf((start + 6) % all.size, (start + 5) % all.size, (start + 4) % all.size)
        fun node() = compose.onAllNodes(target)[0]
        /** Slot [i]'s centre on the panel, in the target's own coordinates (and on the screen, for the tap log). */
        fun aim(i: Int): Pair<Offset, Offset> {
            val panel = compose.onAllNodes(hasTestTag("chat.panel"))[0].fetchSemanticsNode()
            val t = node().fetchSemanticsNode()
            val x = ThemeRowGeometry.slotCentre(i, panel.boundsInRoot.left, panel.boundsInRoot.width, all.size)
            val local = Offset(x - t.positionInRoot.x, t.size.height / 2f)
            return local to (center(t) + (local - Offset(t.size.width / 2f, t.size.height / 2f)))
        }
        // At most 10 s cut (the proof-clip rule; 13.2 s with the waits before, 10.8 s at a 10 s limit, 2026-12-03): a 9 s
        // recording with a 0.5 s lead-in (the row's bob keeps the lead-in from reading as idle), plus the cutter's 0.8 s end
        // hold. Each wait is the motion it shows, and no more:
        // the pop-up's wave (most of ThemeRowMotion.SETTLE_MS), a slot's hop starting, the lift's double hop and hop home, and
        // the second hold's pop-up. On the Pixel the stepped clock runs slower than the wall while it records (the first
        // close, ~1.7 s of motion, took 2.8 s), so the closes wait up to 6 s; that is only a bound, not recorded time.
        val clip = Clip("row-picker", 9, leadMs = 500)
        still(100)
        // 1: hold the character; the row pops up
        clip.log(center(node().fetchSemanticsNode()))
        node().performTouchInput { down(center) }
        still(ThemeRowMotion.HOLD_MS + 700L)
        assertTrue("the row did not open", exists(hasTestTag("themeRow")))
        // 2: slide across three slots, a beat on each
        for (i in path) { val (local, _) = aim(i); node().performTouchInput { moveTo(local) }; still(220) }
        // 3: lift on the third: the double hop, the hop home, kept
        clip.log(aim(path.last()).second)
        node().performTouchInput { up() }
        assertTrue("the row did not close", until(6_000) { !exists(hasTestTag("themeRow")) })
        assertTrue("the pick was not kept", app.state?.settings?.appTheme == all[path.last()].id)
        still(100)
        // 4: hold again and lift where it began: nothing changes
        clip.log(center(node().fetchSemanticsNode()))
        node().performTouchInput { down(center) }
        still(ThemeRowMotion.HOLD_MS + 500L)
        node().performTouchInput { up() }
        assertTrue("the row did not close after the cancel", until(6_000) { !exists(hasTestTag("themeRow")) })
        assertTrue("a lift on the start changed the theme", app.state?.settings?.appTheme == all[path.last()].id)
        still(150)
        clip.finish()
    }

    /**
     * The row held low (pm 2026-12-06, the maintainer: "if i long press i have to also shift up to see the selections bounce"):
     * long-press the character, the row pops up; take the finger down off the row onto the composer, so it covers none of
     * the characters; slide along the composer across three slots (each hops, the chat re-themes) and lift on the third,
     * still low: it is kept. The x alone picks (ThemeRowGeometry.slotAt). A seeded chat on the fake local endpoint.
     */
    @Test fun rowPickerHeldLow() {
        val url = fakeServer(FakeSseServer(lines = 2, delayMs = 10))
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to url, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_LONG_THREAD to 6)
        tapLabel(null, "chats"); tapLabel(null, "long thread", substring = true); still(1_200)
        val app = ctx.applicationContext as TeemoonApplication
        val all = Themes.all
        val target = hasTestTag("chat.jumpCharacter")
        waitFor(target, "no jump character in the chat")
        val start = all.indexOfFirst { it.id == app.state?.settings?.appTheme }.coerceAtLeast(0)
        val path = listOf((start + 6) % all.size, (start + 5) % all.size, (start + 4) % all.size)
        fun node() = compose.onAllNodes(target)[0]
        /** Slot [i]'s centre x on the panel, at the panel's middle height: in the target's own coordinates, and on the screen. */
        fun low(i: Int?): Pair<Offset, Offset> {
            val panel = compose.onAllNodes(hasTestTag("chat.panel"))[0].fetchSemanticsNode()
            val t = node().fetchSemanticsNode()
            val x = i?.let { ThemeRowGeometry.slotCentre(it, panel.boundsInRoot.left, panel.boundsInRoot.width, all.size) } ?: t.boundsInRoot.center.x
            val local = Offset(x - t.positionInRoot.x, panel.boundsInRoot.center.y - t.positionInRoot.y)
            return local to (center(t) + (local - Offset(t.size.width / 2f, t.size.height / 2f)))
        }
        val clip = Clip("row-held-low", 8, leadMs = 500)
        still(100)
        // 1: hold the character; the row pops up
        clip.log(center(node().fetchSemanticsNode()))
        node().performTouchInput { down(center) }
        still(ThemeRowMotion.HOLD_MS + 700L)
        assertTrue("the row did not open", exists(hasTestTag("themeRow")))
        // 2: straight down onto the composer, off the row: the start still holds
        val (down, downOnScreen) = low(null)
        node().performTouchInput { moveTo(down) }; still(300)
        clip.log(downOnScreen)
        // 3: along the composer, a beat on each slot
        for (i in path) { val (local, _) = low(i); node().performTouchInput { moveTo(local) }; still(260) }
        // 4: lift on the third, still low: kept
        clip.log(low(path.last()).second)
        node().performTouchInput { up() }
        assertTrue("the row did not close", until(6_000) { !exists(hasTestTag("themeRow")) })
        assertTrue("the pick under the low finger was not kept", app.state?.settings?.appTheme == all[path.last()].id)
        still(150)
        clip.finish()
    }

    // ── 3 key-save-check, 4 near-key-rejected

    /**
     * Where near.ai's answers come from: `standIn` (-e standIn true) puts [NearGatewayStandIn] in front of every client, so a
     * 401 to the fake key is answered on the device with no network; otherwise near.ai itself answers (pm 2026-11-28: a fake
     * key against live near.ai is free and approved for these clips).
     */
    private val standIn get() = args.getString("standIn") == "true"
    private fun offline(on: Boolean) { shell("svc wifi ${if (on) "disable" else "enable"}"); shell("svc data ${if (on) "disable" else "enable"}"); still(if (on) 3_000 else 1_000) }

    /** "hi" → send → "no api key" → "add a key": THIS setup's key form, over the chat (a2e05d94), the field focused. */
    private fun openKeyFormFromTheAsk() {
        tapTag(null, "chat.composer", settle = 900)
        compose.onAllNodesWithTag("chat.composer")[0].performTextInput("hi"); still(400)
        tapTag(null, "chat.send")
        waitFor(matcher("no api key"), "the no-key ask did not appear", 10_000)
        tapLabel(null, "add a key", settle = 1_200)
        waitFor(keyField(), "\"add a key\" did not open near.ai's key form", 10_000)
        assertFalse("\"add a key\" went through the where sheet", exists(hasText("where")))
        compose.onAllNodes(keyField())[0].performClick(); still(900)
    }

    /**
     * Two saves of a fake near.ai key, as iOS's clip has them. (a) near.ai answers the save's check with a 401 — live, or the
     * stand-in — and the form keeps the key out and says so. (b) A fresh launch with the device offline: the check cannot
     * reach near.ai, "key saved, not checked", ok, and the chat is in front, no where sheet.
     * Host: on the AVD only (`-e toggleNetwork true`: the test turns the network off for (b) and back on), or with the
     * stand-in and the network already off (`-e standIn true -e offline true`).
     */
    @Test fun keySaveCheck() {
        val toggle = args.getString("toggleNetwork") == "true"
        assumeTrue("needs the AVD (-e toggleNetwork true) or the stand-in offline (-e standIn true -e offline true)",
            toggle || (standIn && args.getString("offline") == "true"))
        if (standIn) NearGatewayStandIn.install(FAKE_KEY)
        if (toggle) offline(false)
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_ATTESTATION to "e2eeUnavailable")
        dismissIncidentSheet()
        openKeyFormFromTheAsk()
        val clip = Clip("key-save-check", 30)
        still(600)
        // (a) rejected
        compose.onAllNodes(keyField())[0].performTextInput(FAKE_KEY); still(700)
        tapLabel(clip, "save", settle = 300)
        waitFor(hasTestTag("provider.keyFieldError"), "near.ai's 401 was not said on the form", 20_000)
        assertTrue("the form closed on a rejected key", exists(keyField()))
        Log.w(TAG, "[clip] key-save-check (a): ${nodes(hasTestTag("provider.keyFieldError")).firstOrNull()?.config?.getOrNull(SemanticsProperties.Text)}")
        still(2_200)
        // (b) a fresh launch, offline: nothing from (a) was stored. The relaunch is left out of the clip.
        clip.pause()
        main?.close(); NearGatewayStandIn.uninstall()
        if (toggle) offline(true)
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_ATTESTATION to "e2eeUnavailable")
        dismissIncidentSheet()
        openKeyFormFromTheAsk()
        compose.onAllNodes(keyField())[0].performTextInput(FAKE_KEY); still(300)
        clip.resume(); still(500)
        tapLabel(clip, "save", settle = 300)
        waitFor(matcher(AddEditProviderModelCopy.UNCHECKED_TITLE), "the offline save did not say \"key saved, not checked\"", 15_000)
        still(2_400)
        tapLabel(clip, "ok", settle = 300)
        waitFor(hasTestTag("chat.composer"), "ok did not return to the chat")
        still(800)
        assertFalse("ok left the key form up", exists(keyField()))
        assertFalse("ok left the where sheet up", exists(hasText("where")))
        still(800)
        clip.finish()
        if (toggle) offline(false)
    }

    /**
     * The first send with a key near.ai rejects: the key is the host-key seed (a fake one, written here), near.ai answers the
     * session's attestation with a 401 (live, or the stand-in offline), the "near.ai rejected this key" ask; "fix key" opens
     * the setup's form.
     */
    @Test fun nearKeyRejected() {
        if (standIn) NearGatewayStandIn.install(FAKE_KEY)
        File(ctx.filesDir, UiTestSeeding.KEY_DIR).apply { mkdirs() }.let { File(it, UiTestSeeding.keyFileNames("nearai").first()).writeText(FAKE_KEY) }
        try {
            launch(UiTestSeeding.EXTRA_PRESETS to "nearai")
            dismissIncidentSheet()
            tapTag(null, "chat.composer", settle = 900)
            compose.onAllNodesWithTag("chat.composer")[0].performTextInput("hi"); still(600)
            val clip = Clip("near-key-rejected", 24)
            still(800)
            tapTag(clip, "chat.send", settle = 300)
            waitFor(matcher("near.ai rejected this key"), "no \"near.ai rejected this key\" ask", 30_000)
            still(2_400)
            tapLabel(clip, "fix key", settle = 300)
            waitFor(keyField(), "fix key did not open the key form", 10_000)
            still(2_000)
            clip.finish()
        } finally {
            File(ctx.filesDir, UiTestSeeding.KEY_DIR).deleteRecursively()
        }
    }

    private fun keyField(): SemanticsMatcher = SemanticsMatcher("a password field") { it.config.contains(SemanticsProperties.Password) }

    // ── 5 trust-screen

    /** The trust screen on fixtures (no network, no key; iOS's design-tour "trust-verified"), everyday, then expert. */
    @Test fun trustScreen() {
        TrustFixture.setUp()
        val (s, _) = TrustFixture.snapshot()
        val sc = ActivityScenario.launch(ComponentActivity::class.java); scenario = sc
        sc.onActivity { a -> a.setContent { TeemoonTheme(dark = false) { Surface(Modifier.fillMaxSize()) { TrustScreen(s, onBack = {}, onReverify = {}, onCopyScript = {}) } } } }
        realTime()
        waitFor(matcher("expert"), "the trust screen did not open")
        still(1_000)
        val clip = Clip("trust-screen", 14)
        still(2_000)
        tapLabel(clip, "expert", settle = 300)
        waitFor(matcher("known code"), "the expert view did not open", 10_000)
        still(2_000)
        val root = compose.onAllNodes(isRoot())[0]
        val r = root.fetchSemanticsNode().boundsInWindow
        clip.log(Offset(r.center.x, r.height * 0.7f))
        root.performTouchInput { swipeUp(startY = height * 0.75f, endY = height * 0.3f, durationMillis = 600) }
        still(2_000)
        clip.finish()
        TrustFixture.tearDown()
    }

    // ── 5b green-lock

    /**
     * The title lock green when verified (the maintainer 2026-12-08 via pm: "Yes lock green on title"; stills
     * private notes): a near.ai chat opens verifying, the lock breathing grey in the title
     * pill; the verdict lands and the lock eases to the trust page's verified green. Fixtures only: the near.ai seams answer from
     * the recorded stub (seed_trust_replay=stub, nothing reaches a host), the verdict is the UiTestTrustSeeds seed (verifying, then ok), the
     * audits index the clean committed one (no sheet). Teemoon dark. <= 8 s recorded.
     */
    @Test fun greenLock() {
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_ATTESTATION to "verifying", UiTestSeeding.EXTRA_TRUST_REPLAY to "stub",
            AuditsFixture.clean())
        pickLook(ThemeId.TEEMOON, AppAppearanceMode.DARK); still(800)
        if (imeShown()) main?.onActivity { a -> androidx.core.view.WindowCompat.getInsetsController(a.window, a.window.decorView).hide(androidx.core.view.WindowInsetsCompat.Type.ime()) }
        check(until(5_000) { !imeShown() }) { "the keyboard did not go down" }
        waitFor(hasTestTag("title.lock"), "no title lock on the near.ai chat", unmerged = true)
        val session = (ctx.applicationContext as TeemoonApplication).state!!.session
        fun green(): Int = nodes(hasTestTag("chat.titleBlock")).firstOrNull()?.let { greenPixels(it) } ?: -1
        val clip = Clip("green-lock", 8, leadMs = 600)
        still(2_600)                                             // verifying: the lock breathes grey
        val before = green()
        Log.w(TAG, "[clip] green-lock: lock green pixels while verifying: $before")
        // The verdict lands the way LaunchSeeding writes one: the seed, then trustSeedsChanged(), whose touch() bumps the
        // session's observed version so the title pill recomposes (the removed uiTestSeed setter did the same touch()).
        val after = try {
            main?.onActivity { UiTestTrustSeeds.verdict = TrustSeedSource.Verdict(ai.teemoon.confidential.AttestationState.OK); session.trustSeedsChanged() }
            still(2_400)                                         // verified: eased to solid green
            green().also { Log.w(TAG, "[clip] green-lock: lock green pixels once verified: $it"); clip.finish() }
        } finally {                                              // after the clip ends, so the last frame stays verified
            main?.onActivity { UiTestTrustSeeds.verdict = null; session.trustSeedsChanged() }
        }
        assertTrue("the lock was green while verifying ($before)", before in 0..3)
        assertTrue("the lock is not green once verified ($after)", after > 10)
    }

    private fun greenPixels(n: SemanticsNode): Int {
        val bmp = inst.uiAutomation.takeScreenshot() ?: return -1
        val p = runCatching { n.layoutInfo.coordinates.positionOnScreen() }.getOrNull() ?: return -1
        val b = n.boundsInWindow
        var count = 0
        for (y in p.y.toInt().coerceAtLeast(0) until (p.y + b.height).toInt().coerceAtMost(bmp.height))
            for (x in p.x.toInt().coerceAtLeast(0) until (p.x + b.width).toInt().coerceAtMost(bmp.width)) {
                val c = bmp.getPixel(x, y); val r = c shr 16 and 0xff; val g = c shr 8 and 0xff; val bl = c and 0xff
                if (g > 100 && g - r > 50 && g - bl > 30) count++
            }
        return count
    }

    // ── 6 incident-sheet

    /**
     * A fresh install (the host reinstalls the e2e app) with the audits index at teemoonai/audits 39eed56 in the app's
     * cache — the closed 6–8 November near.ai record, fetched "now" so no fetch goes out — opens a near.ai chat: the sheet
     * rises with the title lock orange behind it, its title keeps "6–8 nov" on one line, "got it" drops it, and the lock
     * goes back to its normal colour.
     */
    @Test fun incidentSheet() {
        val dir = File(ctx.filesDir, "audit-index").apply { mkdirs() }
        File(dir, "index.json").writeBytes(InstrumentationRegistry.getInstrumentation().context.assets.open("proofclips/audits_index_incidents_39eed56.json").readBytes())
        File(dir, "fetched-at").writeText(System.currentTimeMillis().toString())
        val clip = Clip("incident-sheet", 16, fromLauncher = true)
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_ATTESTATION to "e2eeUnavailable", waitComposer = false)
        waitFor(hasTestTag("incidentSheet.gotIt"), "no incident sheet on a fresh install", 25_000)
        // The empty chat focused its composer and the keyboard rose over the sheet (AVD, 2026-11-28; fixed in 681b5d76): it
        // must stay down while the sheet is up.
        still(1_500)
        assertFalse("the keyboard is up over the incident sheet", imeShown())
        val title = nodes(hasTestTag("incidentSheet.title")).firstOrNull() ?: error("the sheet has no title")
        val layout = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        runCatching { compose.onAllNodesWithTag("incidentSheet.title", useUnmergedTree = true)[0].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) } }
            .onFailure { Log.w(TAG, "[clip] no text layout on the incident title: $it") }
        layout.firstOrNull()?.let { l ->
            val lines = (0 until l.lineCount).map { l.layoutInput.text.text.substring(l.getLineStart(it), l.getLineEnd(it)) }
            Log.w(TAG, "[clip] incident title lines: $lines")
            assertFalse("the title broke inside its dates: $lines", lines.any { it.trimEnd().endsWith("6–") || it.trimEnd().endsWith("6-") })
        }
        Log.w(TAG, "[clip] incident title: ${title.config.getOrNull(SemanticsProperties.Text)}")
        still(2_200)
        val lock = nodes(hasTestTag("chat.titleBlock")).firstOrNull()
        val before = lock?.let { orangePixels(it) } ?: -1
        Log.w(TAG, "[clip] lock orange pixels with the sheet up: $before")
        tapTag(clip, "incidentSheet.gotIt", settle = 300)
        assertTrue("timed out: !exists(hasTestTag(incidentSheet.gotIt))", until(5_000) { !exists(hasTestTag("incidentSheet.gotIt")) })
        still(1_000)
        val after = nodes(hasTestTag("chat.titleBlock")).firstOrNull()?.let { orangePixels(it) } ?: -1
        Log.w(TAG, "[clip] lock orange pixels after got it: $after")
        assertTrue("the title lock is not orange while the sheet is unseen ($before)", before > 10)
        assertTrue("the title lock stayed orange after got it ($after)", after in 0..3)
        still(1_600)
        clip.finish()
    }

    // ── 6b exposure-show-rule

    /**
     * pm's re-cut (2026-12-07, after comparing with iOS's clip private notes): a near.ai user
     * with three chats marked inside the committed fixture's window (6–8 nov, audits index 39eed56 in the cache, no fetch) picks the
     * filter from the menu ("all" first): the list WITH matches, the qualifier, its link and the badges. Then the marked chats go
     * (UiTestSeeding.dropIncidentMarkedThreads, the store's own delete) and the list turns to the empty result: the qualifier at body
     * size and the "what happened" link.
     */
    @Test fun exposureShowRule() {
        val dir = File(ctx.filesDir, "audit-index").apply { mkdirs() }
        File(dir, "index.json").writeBytes(InstrumentationRegistry.getInstrumentation().context.assets.open("proofclips/audits_index_incidents_39eed56.json").readBytes())
        File(dir, "fetched-at").writeText(System.currentTimeMillis().toString())
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_ATTESTATION to "e2eeUnavailable", UiTestSeeding.EXTRA_INCIDENT_THREADS_AT to "2026-11-06", waitComposer = false)
        dismissIncidentSheet()
        tapLabel(null, "chats"); still(1_000)
        waitFor(hasTestTag("threads.filterButton"), "a near.ai user with marked chats is not offered the filter", 10_000)
        // the half-open sheet's lazy list composes only the top rows (Pixel, 2026-12-07: "summarise the lease agreement" sat below the fold
        // until the filter narrowed the list), so the seeding is read from the badge on the one marked row in view
        waitFor(hasTestTag("threads.exposedBadge"), "the seeded marked chats are not listed", 10_000, unmerged = true)
        val clip = Clip("exposure-show-rule", 10, leadMs = 600)
        still(700)
        tapTag(clip, "threads.filterButton", settle = 700)
        tapTag(clip, "threads.filterMenu.exposed", settle = 900)
        waitFor(hasTestTag("threads.filterLink"), "no \"what happened\" link after filtering", 5_000)
        waitFor(hasText("summarise the lease agreement"), "the filtered list does not show the marked chats", 5_000, unmerged = true)
        // filtered, every row is marked and the badges are hidden (iOS ChatFilterBar.showsExposureBadges, android ThreadsScreen): the list with
        // matches is the qualifier, its link and the marked rows; the badges were on the list before the filter (ChatFilterBTest.theShowRuleClipFlow)
        assertFalse("badges under the filter", existsUnmerged(hasTestTag("threads.exposedBadge")))
        still(2_300)
        inst.runOnMainSync { UiTestSeeding.dropIncidentMarkedThreads() }
        waitFor(hasTestTag("threads.filterLink"), "no \"what happened\" link on the empty result", 5_000)
        assertTrue("the marked chats are gone", until(4_000) { !existsUnmerged(hasText("summarise the lease agreement")) })
        assertFalse("a plain \"no results\" under the empty state", exists(hasText("no results")))
        still(2_200)
        clip.finish()
    }

    private fun imeShown(): Boolean {
        var shown = false
        main?.onActivity { a -> shown = a.window.decorView.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true }
        return shown
    }

    /** A near.ai launch on a device that has not seen the incident shows its sheet first; clips that are not about it close it. */
    private fun dismissIncidentSheet() {
        val gotIt = hasTestTag("incidentSheet.gotIt")
        if (until(6_000) { exists(gotIt) }) {
            compose.onAllNodes(gotIt)[0].performClick(); until(5_000) { !exists(gotIt) }; still(800)
        }
    }

    // ── 7 image-title

    /** A chat started with only a pasted photo: the reply lands, and the chat is titled "image" in the list. */
    @Test fun imageTitle() {
        val url = fakeServer(FakeSseServer(lines = 2, delayMs = 10, ollama = true, ollamaVision = true, reply = "A plain orange square."))
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to url, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_LOCAL_KIND to "ollama")
        // the where sheet asks each home machine what its models can do (AppState.refreshHome): the fake Ollama says vision,
        // so the photo goes to the model instead of the "can't see images" path
        tapTag(null, "chat.whereChip", settle = 3_000); tapLabel(null, "close", settle = 1_200)
        val png = File(File(ctx.filesDir, "attachments").apply { mkdirs() }, "proofclip-orange.png")
        val bmp = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).also { Canvas(it).drawColor(0xFFFF9500.toInt()) }
        png.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", png)
        // through the app's own copy (the image viewer's "copy"): a paste reads teemoon's own provider only for a URI it put
        // on the clipboard itself (Clipboard.ownImageCopies); a bare setPrimaryClip pasted as "this image couldn't be read"
        inst.runOnMainSync { Clipboard.copy(ctx, ClipData(ClipDescription("image", arrayOf("image/png")), ClipData.Item(uri))) }
        still(4_000)   // the system's "copied" preview leaves the corner
        val field = compose.onAllNodesWithTag("chat.composer")[0]
        val clip = Clip("image-title", 22)
        still(600)
        clip.log(center(field.fetchSemanticsNode()))
        field.performClick(); still(900)
        clip.log(center(field.fetchSemanticsNode()))
        field.performTouchInput { longClick(center, durationMillis = 900) }; still(900)
        field.performSemanticsAction(SemanticsActions.PasteText); still(300)
        waitFor(hasTestTag("chat.image.remove"), "the pasted photo is not in the composer", 8_000)
        still(1_200)
        tapTag(clip, "chat.send", settle = 300)
        waitFor(matcher("orange square", substring = true), "the reply never landed", 20_000)
        assertTrue("timed out: !exists(hasTestTag(chat.stop))", until(20_000) { !exists(hasTestTag("chat.stop")) })
        still(1_400)
        tapLabel(clip, "chats", settle = 300)
        // 1.2.0 titles a chat from its first reply (the generated title; no title is stored at send), so the list shows the
        // title the fake model wrote, not 1.1.2's "image" placeholder. The fake answers every request with the same reply, so the
        // match is held to the list (threads.list): the reply bubble says "orange square" too.
        waitFor(hasText("orange square", substring = true, ignoreCase = true) and hasAnyAncestor(hasTestTag("threads.list")), "the chat does not carry its generated title (\"…orange square…\") in the list", 15_000)
        still(2_400)
        clip.finish()
    }

    private companion object { const val TAG = "teemoon"; const val FAKE_KEY = "fake-key-for-the-clip-0000" }
}

/**
 * A stand-in for near.ai's gateway, in the test only: an interceptor at the head of every client the app builds
 * (TeemoonHttp.builder() copies the shared client's interceptors) that answers any *.near.ai request carrying the clip's
 * fake key with near.ai's own 401, and near.ai's keyless endpoint directory with one line for the preset's model, before a
 * byte leaves the device. Anything else goes on as it would. Put in place by
 * reflection on TeemoonHttp's private shared client, so the shipped code has no hook for it; installed before the app's
 * first client is built (each clip launches the app after it).
 */
internal object NearGatewayStandIn {
    @Volatile private var key: String? = null
    private val interceptor = okhttp3.Interceptor { chain ->
        val r = chain.request(); val k = key
        // near.ai's keyless directory of direct hosts, for the preset's model: without it the session never gets as far as
        // asking the gateway with the key (offline it read "no direct host … degraded" and asked the list-failed question)
        if (k != null && r.url.toString() == ai.teemoon.providers.EndpointDirectory.DIRECTORY_URL) {
            Log.w("teemoon", "[clip] stand-in: the endpoint directory")
            val body = "{\"endpoints\":[{\"domain\":\"glm-5-3-flash.completions.near.ai\",\"models\":[\"${Provider.nearAI.model}\"]}]}"
            return@Interceptor okhttp3.Response.Builder().request(r).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
        if (k != null && (r.url.host == "near.ai" || r.url.host.endsWith(".near.ai")) && r.header("Authorization") == "Bearer $k") {
            Log.w("teemoon", "[clip] stand-in: 401 to ${r.url.encodedPath}")
            okhttp3.Response.Builder().request(r).protocol(okhttp3.Protocol.HTTP_1_1).code(401).message("Unauthorized")
                .body("{\"error\":{\"message\":\"Invalid API key\",\"type\":\"invalid_request_error\"}}".toResponseBody("application/json".toMediaType())).build()
        } else chain.proceed(r)
    }
    private val wrapped by lazy { okhttp3.OkHttpClient.Builder().addInterceptor(interceptor).build() }

    fun install(fakeKey: String) {
        key = fakeKey
        val field = ai.teemoon.providers.TeemoonHttp::class.java.getDeclaredField("shared\$delegate").apply { isAccessible = true }
        val lazy = field.get(ai.teemoon.providers.TeemoonHttp)
        val value = lazy.javaClass.getDeclaredField("_value").apply { isAccessible = true }
        val before = value.get(lazy)
        if (before is okhttp3.OkHttpClient && before.interceptors.contains(interceptor)) return
        // a client built before this point has no stand-in: say so, the clip would then reach the real host
        if (before is okhttp3.OkHttpClient) Log.w("teemoon", "[clip] stand-in: the shared client was already built; clients built before now go to the network")
        value.set(lazy, if (before is okhttp3.OkHttpClient) before.newBuilder().addInterceptor(interceptor).build() else wrapped)
        Log.w("teemoon", "[clip] stand-in for near.ai's gateway installed")
    }
    fun uninstall() { key = null }
}

/** The app's words the clips wait for, as the screens show them (KeySaveCopy is the production constant). */
private object AddEditProviderModelCopy { const val UNCHECKED_TITLE = ai.teemoon.providers.AddEditProviderModel.KeySaveCopy.UNCHECKED_TITLE }

/**
 * The trust screen's fixtures: TrustUi112Fixtures (app/src/test, TrustUi112SnapshotTest) cut to what the clip shows — a
 * settled near.ai session on AttestationRecord.preview, the audits index's closed 6–8 November incident (39eed56), and the
 * model enclave's readers. Fixture data only; every string on screen is the production one.
 */
internal object TrustFixture {
    private val NOW: Instant = Instant.parse("2026-11-26T12:00:00Z")
    private const val PAGE = "incidents/2026-11-06-nearai-sglang.md"
    private var savedZone: TimeZone? = null

    fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
        savedZone = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }
    fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null; savedZone?.let { TimeZone.setDefault(it) } }

    private val incident = AuditIndex.Incident("closed",
        "Between 6 and 8 November 2026, an attacker ran code inside one near.ai server through a flaw in its SGLang engine and could see requests in progress there, encrypted ones included; near.ai says it is fixed.",
        listOf(AuditIndex.Incident.Scope("provider", "nearai")), AuditIndex.Incident.Window("2026-11-06", "2026-11-08"), null)

    private fun audit(): AuditIndex = AuditIndex(fixedIndex = AuditIndex.Index(schema = 1, images = emptyMap(), manifests = emptyMap(), measured = emptyList(),
        incidents = AuditIndex.Incidents(mapOf(PAGE to incident))).copy(verdictClass = mapOf(
        "images/nearaidev/vllm-proxy-rs/sha256-11.md" to "qualified-pass", "images/lmsysorg/sglang/sha256-22.md" to "private",
        "images/nearaidev/compose-manager/sha256-44.md" to "private")))

    private fun img(name: String, page: String?, role: PlaintextExposure.Role? = null, cap: PlaintextExposure.Capability? = null) =
        ImageEntry(id = name, name = name, kind = ImageEntry.Kind.REGISTRY, plaintextRole = role, capability = cap, auditURL = page?.let { "${AuditIndex.WEB_BASE}/$it" })

    private fun group() = EnclaveGroup(id = "model", role = "model", primary = true, binding = "", mrConfig = null, quoteVerified = true, images = listOf(
        img("nearaidev/vllm-proxy-rs", "images/nearaidev/vllm-proxy-rs/sha256-11.md", role = PlaintextExposure.Role.E2EE_TERMINATOR),
        img("lmsysorg/sglang", "images/lmsysorg/sglang/sha256-22.md", role = PlaintextExposure.Role.MODEL_SERVER),
        img("nearaidev/compose-manager", "images/nearaidev/compose-manager/sha256-44.md", cap = PlaintextExposure.Capability.PROCESS_ACCESS),
        img("otel/opentelemetry-collector-contrib", null, cap = PlaintextExposure.Capability.LOG_ACCESS)))

    private val scope = NearTrustScope(deployLogBinding = DeployLogBinding.Bound, bootLogReplay = BootLogReplay.Matches, composeManager = null,
        runningServices = emptyList(), launcherIndex = LauncherIndex.NotChecked)

    fun snapshot(): Pair<TrustSnapshot, Provider> {
        val record = AttestationRecord.preview.copy(nvidiaPayload = "{}", fetchedAt = Instant.now())
        val p = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true, now = { NOW }),
            sealedModels = ai.teemoon.confidential.SealedModels(object : ai.teemoon.confidential.SealedModelStore { var held: Set<String>? = null; override fun read() = held; override fun write(ids: Set<String>?) { held = ids } }))
        s.attestation = record; s.lastRequestUsedE2EE = true
        val ok = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")
        s.dcapVerification = RecordDcapVerification(gateway = ok, model = ok)
        s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
        s.imageProvenance = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())
        val a = audit()
        var snap = trustSnapshot(s, p, audit = a, incidentSeen = { false })
        snap = snap.copy(expert = snap.expert.copy(enclaveGroups = listOf(group()), scope = scope))
        return snap to p
    }
}
