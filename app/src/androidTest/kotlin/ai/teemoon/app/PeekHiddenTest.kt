package ai.teemoon.app

// android-only: the red-first device test for fix/120-peek-hidden (the maintainer 2026-12-09 watching a Pixel run of 452f4720, via review: "I can clearly
// see the moon in the composer blurred but visible"). The e2e app on the `teemoon` AVD: a seeded long thread on a fake local endpoint, nothing
// sent; the teemoon theme, its moon in its peek seat on the composer panel's top edge. His iPhone (the planning notes
// reference.png) shows none of the peeker through the panel: the panel hides what is behind it, the character as the transcript.
//
// iOS hides it the same way (teemoon-ios 09461509, ChatView.swift:445-455 `peekerCover`, drawn under the panel at :693-694: the chat's ground
// in the panel's shape across the peeker's columns, so dark's glass blurs flat ground; stills the planning notes
// 09461509/). This is iOS's check, JumpCharacterChatTests.testThePanelCoversAPeekersLowerPart (teemoonTests/JumpCharacterChatTests.swift:166),
// on the device: every peeker theme, light and dark, every pixel of the panel's body over the character equals the panel's own colour within
// [LIMIT] (8/255 a channel, iOS's). Android's panel draws no glass rim (no refraction), so iOS's dark rim allowance (`glassRimRows`) has no
// counterpart: the band starts 3 dp below the panel's top (past its edge line) for every row. Zone: x the character's drawing's bounds within
// the panel (12 dp in from its left, and from its right 12 dp + the theme's corner radius + 2 dp, iOS's corner rule); y down to the drawing's foot or 4 dp above the chip row (the send sits under the
// character), whichever is higher. The panel's colour: the commonest colour of the same rows from 45% of the panel's width to 40 dp left of
// the drawing (iOS reads the panel's middle; here the placeholder sits there). A sanity read above the edge: the drawing's visible part is
// there (its pixels off the ground by more than 40 levels), or the test read nothing and fails.
//
// Steps: each peeker theme at rest on its seat at the thread's end; and teemoon's moon tapped while the jump shows (the thread scrolled up),
// its reaction (TIP_AND_DROP: it tips, presses down on the edge, hops) sampled every 48 ms of the clock for 1.2 s: the press ducks it deeper.

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class PeekHiddenTest {
    @get:Rule val compose = emptyComposeRule()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private var scenario: ActivityScenario<*>? = null
    private var server: FakeSseServer? = null

    @After fun tearDown() { scenario?.close(); server?.close() }

    private fun still(ms: Long) { val end = SystemClock.uptimeMillis() + ms; while (SystemClock.uptimeMillis() < end) { compose.mainClock.advanceTimeBy(16); Thread.sleep(16) } }
    private fun until(ms: Long, cond: () -> Boolean): Boolean { val end = SystemClock.uptimeMillis() + ms; while (!cond()) { if (SystemClock.uptimeMillis() > end) return false; still(50) }; return true }
    private fun shell(cmd: String): String = inst.uiAutomation.executeShellCommand(cmd).use { pfd -> android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().readText() }
    private fun e2eInFront(): Boolean = runCatching { inst.uiAutomation.rootInActiveWindow?.packageName?.toString() }.getOrNull() == ctx.packageName

    private fun open(theme: ThemeId, mode: AppAppearanceMode) {
        if (scenario != null) { setTheme(theme, mode); return }
        server = FakeSseServer(lines = 2, delayMs = 10)
        val intent = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(UiTestSeeding.EXTRA_FLAG, true); putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true); putExtra(UiTestSeeding.EXTRA_NO_BRAVE_KEY, true)
            putExtra(UiTestSeeding.EXTRA_LOCAL_ENDPOINT, server!!.baseUrl); putExtra(UiTestSeeding.EXTRA_LOCAL_MODEL, "fake-model"); putExtra(UiTestSeeding.EXTRA_LONG_THREAD, 6)
        }
        scenario = ActivityScenario.launch<MainActivity>(intent)
        compose.mainClock.autoAdvance = false
        check(until(20_000) { compose.onAllNodes(hasTestTag("chat.composer")).fetchSemanticsNodes().isNotEmpty() }) { "the chat did not open" }
        still(2_500)
        setTheme(theme, mode)
        if (compose.onAllNodes(hasTestTag("chat.transcript")).fetchSemanticsNodes().isEmpty()) {
            for (label in listOf("chats", "long thread")) {
                val m = hasText(label, substring = true) or hasContentDescription(label, substring = true)
                check(until(20_000) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }) { "no \"$label\" on screen" }
                compose.onAllNodes(m)[0].performClick(); still(900)
            }
        }
        check(until(20_000) { compose.onAllNodes(hasTestTag("chat.transcript")).fetchSemanticsNodes().isNotEmpty() }) { "the long chat did not open" }
        still(1_500)
    }

    private fun setTheme(theme: ThemeId, mode: AppAppearanceMode) {
        val settings = (ctx.applicationContext as TeemoonApplication).state?.settings ?: error("no settings")
        settings.appTheme = theme; settings.appAppearanceMode = mode; still(1_500)
    }

    private fun bounds(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInWindow ?: error("no $tag on screen")

    private fun dist(a: Int, b: Int) = maxOf(abs((a shr 16 and 255) - (b shr 16 and 255)), abs((a shr 8 and 255) - (b shr 8 and 255)), abs((a and 255) - (b and 255)))

    /** One frame: (the worst zone pixel's distance to the panel's fill, the zone's pixels off it by more than [LIMIT], the drawing's visible part's most distant pixel above the edge). */
    private data class Read(val worst: Int, val off: Int, val zone: Int, val visible: Int)

    private fun read(shot: Bitmap, theme: ThemeId): Read {
        val d = ctx.resources.displayMetrics.density
        val p = bounds("chat.panel"); val a = runCatching { bounds("chat.jumpCharacter.art") }.getOrElse { bounds("theme.mascot") }; val chips = bounds("chat.whereChip")   // a mascot character keeps its theme tag
        check(a.bottom > p.top + 8 * d && a.top < p.top - 8 * d) { "the character is not in its peek seat: art $a, panel $p" }
        // clear of the panel's rounded corner, as iOS's (p.w - 16 - panelRadius - 2): 12 dp in from the bounds' side, the theme's corner, 2 more
        val corner = Themes.of(theme).shape.panelRadius.value
        val x0 = maxOf(a.left, p.left + 12 * d).toInt(); val x1 = minOf(a.right, p.right - (12 + corner + 2) * d).toInt()
        val y0 = (p.top + 3 * d).toInt(); val y1 = minOf(a.bottom, chips.top - 4 * d).toInt()
        val fx0 = (p.left + p.width * 0.45f).toInt(); val fx1 = (a.left - 40 * d).toInt()
        check(x1 - x0 > 20 * d && y1 - y0 > 8 * d && fx1 - fx0 > 20 * d) { "no zone to read: x $x0..$x1 y $y0..$y1 fill x $fx0..$fx1 (panel $p, art $a, chips $chips)" }
        val fill = IntArray((fx1 - fx0) * (y1 - y0)).also { shot.getPixels(it, 0, fx1 - fx0, fx0, y0, fx1 - fx0, y1 - y0) }
            .map { it and 0xFFFFFF }.groupingBy { it }.eachCount().maxBy { it.value }.key
        val zone = IntArray((x1 - x0) * (y1 - y0)).also { shot.getPixels(it, 0, x1 - x0, x0, y0, x1 - x0, y1 - y0) }
        val ds = zone.map { dist(it and 0xFFFFFF, fill) }
        // above the edge: the drawing's visible part against the ground just left of it, at the same rows
        val vy0 = maxOf(0, (p.top - 20 * d).toInt()); val vy1 = (p.top - 4 * d).toInt()
        val ground = shot.getPixel(maxOf(0, (a.left - 24 * d).toInt()), (vy0 + vy1) / 2) and 0xFFFFFF
        var visible = 0
        for (y in vy0 until vy1) for (x in x0 until x1) visible = maxOf(visible, dist(shot.getPixel(x, y) and 0xFFFFFF, ground))
        return Read(ds.max(), ds.count { it > LIMIT }, ds.size, visible)
    }

    private fun save(dir: File, name: String, shot: Bitmap) {
        val f = File(dir, "$name.png"); f.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        shell("cp ${f.absolutePath} /data/local/tmp/peek-hidden/")
    }

    /** [themes] at their seats, in one launch; the first of them also ducked when [duck]. One failure message for every theme that shows through. */
    private fun assertHidden(mode: AppAppearanceMode, themes: List<ThemeId>, duck: Boolean) {
        val failures = ArrayList<String>()
        for ((i, theme) in themes.withIndex()) runCatching { assertHidden(theme.stored.lowercase() + "-" + mode.name.lowercase(), theme, mode, duck && i == 0) }
            .onFailure { failures += it.message ?: it.toString() }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun assertHidden(name: String, theme: ThemeId, mode: AppAppearanceMode, duck: Boolean) {
        open(theme, mode)
        val dir = File(ctx.getExternalFilesDir(null), "peek-hidden").apply { mkdirs() }
        shell("mkdir -p /data/local/tmp/peek-hidden")
        val reads = ArrayList<Pair<String, Read>>()
        fun frame(label: String, keep: Boolean) {
            check(until(4_000) { e2eInFront() }) { "the e2e app is not in front" }
            val shot = inst.uiAutomation.takeScreenshot() ?: error("no screenshot")
            val r = read(shot, theme); reads += label to r
            Log.w(TAG, "[peek-hidden] $name $label worst %d off %d/%d visible %d panel %s art %s".format(r.worst, r.off, r.zone, r.visible, bounds("chat.panel"), runCatching { bounds("chat.jumpCharacter.art") }.getOrElse { bounds("theme.mascot") }))
            if (keep) save(dir, "$name-$label", shot)
        }
        still(6_000)   // the idle comes to rest on its seat
        frame("seat", keep = true)
        if (duck) {
            val t = compose.onAllNodes(hasTestTag("chat.transcript"))[0]
            t.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -600f * ctx.resources.displayMetrics.density) }; still(1_200)
            compose.onAllNodes(hasTestTag("chat.jumpCharacter"), useUnmergedTree = true)[0].performClick()
            for (i in 0 until 25) { compose.mainClock.advanceTimeBy(48); Thread.sleep(40); frame("duck%02d".format(i), keep = false) }
            // back to the thread's end for the next theme
            t.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1_000_000f) }; still(1_500)
        }
        val worst = reads.maxBy { it.second.worst }
        val lines = reads.joinToString("\n") { (l, r) -> "$l worst ${r.worst} off ${r.off}/${r.zone} visible ${r.visible}" }
        File(dir, "$name.txt").writeText(lines); shell("cp ${File(dir, "$name.txt").absolutePath} /data/local/tmp/peek-hidden/")
        Log.w(TAG, "[peek-hidden] $name worst %d at %s (limit %d)".format(worst.second.worst, worst.first, LIMIT))
        assertTrue("$name: the character's visible part is not on screen above the panel (most distant pixel ${reads[0].second.visible}): nothing was read", reads[0].second.visible > 40)
        assertTrue("$name: the character shows through the panel: ${worst.second.off} of ${worst.second.zone} pixels of the panel's body over it more than $LIMIT/255 a channel off the panel's fill, the worst ${worst.second.worst} (${worst.first})",
            worst.second.off == 0)
    }

    /** Every offered theme whose character peeks, teemoon first (its moon is the one the maintainer saw, and the one ducked). */
    private val peekers = listOf(ThemeId.TEEMOON) + Themes.all.filter { it.character?.seat == CharacterSeat.PEEK && it.id != ThemeId.TEEMOON }.map { it.id }

    @Test fun peekersDark() = assertHidden(AppAppearanceMode.DARK, peekers, duck = true)
    @Test fun peekersLight() = assertHidden(AppAppearanceMode.LIGHT, peekers, duck = true)

    private companion object {
        const val TAG = "teemoon"
        /** iOS's: a channel more than 8/255 off the panel's colour is a pixel of something behind it (the AVD's fill is flat: ComposerPanelFillTest, 1/255). */
        const val LIMIT = 8
    }
}
