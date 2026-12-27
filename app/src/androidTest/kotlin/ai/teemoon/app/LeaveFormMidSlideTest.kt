package ai.teemoon.app

// android-only: a form's sheet let go to leave while its save's check is still out, on the app's own clock and with real
// touches (RealClockDriver: a compose rule would step the slide by hand). The answer lands while the sheet slides away.

import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Lists one model to any key; between [hold] and [release] an answer waits. */
private class HeldModels : AutoCloseable {
    @Volatile private var gate = CountDownLatch(0)
    val asked = AtomicInteger(0); val answered = AtomicInteger(0)
    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")); val port get() = socket.localPort
    init { thread(isDaemon = true) { while (true) { val c = try { socket.accept() } catch (_: Exception) { break }
        thread(isDaemon = true) { runCatching { c.use {
            val r = c.getInputStream().bufferedReader(); val first = r.readLine(); while (r.readLine()?.isNotEmpty() == true) {}
            asked.incrementAndGet(); gate.await()
            val list = first.contains(" /v1/models"); val body = if (list) """{"object":"list","data":[{"id":"fake-model","object":"model"}]}""" else """{"error":"no"}"""
            c.getOutputStream().write("HTTP/1.1 ${if (list) "200 OK" else "404 Not Found"}\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray()); c.getOutputStream().flush()
            answered.incrementAndGet()
        } } } } } }
    fun hold() { gate = CountDownLatch(1) }
    fun release() = gate.countDown()
    override fun close() { release(); socket.close() }
}

@RunWith(AndroidJUnit4::class)
class LeaveFormMidSlideTest : RealClockDriver() {
    private val models = HeldModels()
    private var answeredBefore = 0
    private val app get() = (ctx.applicationContext as TeemoonApplication).state!!
    private val saved get() = app.providers.value.size
    private var scaleBefore: String? = null
    /** Animations on, whatever the run set: with them off the app has no slide (it reads that once, as its window is drawn). */
    private fun slidesOn() { scaleBefore = shell("settings get global animator_duration_scale").trim(); slideScale(1) }
    private fun slideScale(x: Int) { shell("settings put global animator_duration_scale $x"); Thread.sleep(300) }
    private fun slidesAsBefore() {
        val b = scaleBefore ?: return; scaleBefore = null
        shell(if (b == "null") "settings delete global animator_duration_scale" else "settings put global animator_duration_scale $b")
    }
    @After fun closeModels() { slidesAsBefore(); models.close() }

    private fun has(tag: String) = onTree { all -> all.any { it.tag() == tag } }
    private fun until(why: String, ms: Long = 20_000, ok: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + ms
        while (!ok()) { assertTrue(why, SystemClock.uptimeMillis() < end); Thread.sleep(10) }
    }
    private fun SemanticsNode.below(): List<SemanticsNode> = listOf(this) + children.flatMap { it.below() }
    /** Its own click, or its nearest clickable ancestor's: the set-up, not what is tested. */
    private fun click(what: String, m: (SemanticsNode) -> Boolean) {
        until("no $what") { onTree { all -> all.any(m) } }
        assertTrue("$what is not clickable", onTree { all ->
            all.filter(m).firstNotNullOfOrNull { n -> (listOf(n) + generateSequence(n.parent) { it.parent } + n.below()).firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick)?.action } }?.invoke() == true })
        Thread.sleep(700)
    }
    private fun clickTag(t: String) = click(t) { it.tag() == t }
    private fun clickText(s: String) = click("\"$s\"") { it.text().contains(s) || it.desc().contains(s) }
    private fun type(tag: String, s: String) {
        until("no $tag") { has(tag) }
        onTree { all -> all.first { it.tag() == tag }.below().firstNotNullOf { it.config.getOrNull(SemanticsActions.SetText)?.action }.invoke(androidx.compose.ui.text.AnnotatedString(s)) }
        Thread.sleep(300)
    }
    /** The one sheet, the form a page in it. */
    private fun sheetTop(): Float? = onTree { all -> all.lastOrNull { it.tag() == "sheet" }?.boundsInWindow?.top }
    /** The form is drawn: its save button is a spinner while the check is out, so not by that. */
    private fun formUp() = has("form.advanced")

    /** A custom server's form, connected and ready to save, then its save tapped with the check's answer held back. */
    private fun saveWithItsCheckOut(fieldInUse: Boolean = false) {
        slidesOn()
        scenario = ActivityScenario.launch(Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); putExtra(UiTestSeeding.EXTRA_FLAG, true); putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)
            AuditsFixture.clean().let { (k, v) -> putExtra(k, v as String) }
        })
        waitFor("no composer") { byTag("chat.composer") }; Thread.sleep(1_500)
        clickTag("chat.whereChip"); clickText("use a cloud api"); clickTag("cloudKey.custom"); clickTag("form.advanced"); clickText("use http")
        type("form.address", "127.0.0.1:${models.port}/v1"); type("key.field", "token-TESTtestTESTtestTEST1234")
        clickTag("form.connect"); until("the server's model never listed") { byLabel("fake-model") != null }
        if (fieldInUse) { focusTheKey(); Thread.sleep(1_000) }   // the keyboard is up
        else scenario!!.onActivity { it.currentFocus?.clearFocus(); it.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.window.decorView.windowToken, 0) }; Thread.sleep(800)
        models.hold(); val before = models.asked.get(); answeredBefore = models.answered.get()
        clickTag("provider.save"); until("the save's check never went out") { models.asked.get() > before }
        if (fieldInUse) { if (!keyInUse()) focusTheKey(); assertTrue("precondition: the field is in use", keyInUse()) }
        assertEquals("precondition: nothing saved yet", 0, saved)
    }

    private fun focusTheKey() { onTree { all -> all.first { it.tag() == "key.field" }.below().firstNotNullOf { it.config.getOrNull(SemanticsActions.RequestFocus)?.action }.invoke() }; Thread.sleep(300) }
    private fun keyInUse() = onTree { all -> all.first { it.tag() == "key.field" }.below().any { it.config.getOrNull(SemanticsProperties.Focused) == true } }

    /** The sheet dragged by its header to [share] of the screen and let go at rest, its slide eight times as long. */
    private fun letGo(share: Float = 0.70f) {
        assertE2eInFront(); slideScale(8)
        val m = ctx.resources.displayMetrics; val x = m.widthPixels / 2f; val y0 = sheetTop()!! + 24f; val y1 = m.heightPixels * share
        val d = SystemClock.uptimeMillis(); inject(MotionEvent.ACTION_DOWN, d, x, y0)
        for (i in 1..25) { Thread.sleep(10); inject(MotionEvent.ACTION_MOVE, d, x, y0 + (y1 - y0) * i / 25) }
        repeat(25) { Thread.sleep(16); inject(MotionEvent.ACTION_MOVE, d, x, y1) }   // held still past the velocity tracker's 100 ms: no fling
        inject(MotionEvent.ACTION_UP, d, x, y1)
    }

    /** The answer comes now, with the sheet still on its way out; the slide then ends and nothing was saved. */
    private fun answerMidSlideSavesNothing() {
        models.release(); until("the check never answered", 5_000) { models.answered.get() > answeredBefore }
        assertTrue("precondition: the check answered during the slide", formUp())
        until("the sheet never left") { !formUp() }
        Thread.sleep(1_500)
        assertEquals("a setup was saved by a form the user had let go to leave", 0, saved)
    }

    /**
     * protects: (a form let go to leave saves nothing), and the host's half of it (MainActivity's `gone`): while the sheet slides away the route has not
     * moved, and a redraw then (a pull on a computer, ticking) told the form it was back, so the late answer saved it.
     */
    @Test fun aFormLetGoToLeaveSavesNothingThoughItIsRedrawnAsItSlides() {
        saveWithItsCheckOut(); letGo()
        inst.runOnMainSync { app.downloads.start("tick-model", "http://127.0.0.1:1") }   // one change of the list the form draws from
        Thread.sleep(500)   // the redraw has happened (the slide takes over two seconds): an answer before it proves nothing
        answerMidSlideSavesNothing()
    }

    /**
     * protects: a sheet let go ends closed or at a resting height, a field in use or not. The field, scrolled into view as the sheet
     * shrank, pulled it back up: it parked half-way and "save" did nothing (this device, 2026-12-22, 2 of 2; motion/SheetReleaseTest).
     */
    @Test fun aFormLetGoWithItsFieldInUseLeavesAndSavesNothing() {
        saveWithItsCheckOut(fieldInUse = true); letGo()
        Thread.sleep(500)
        answerMidSlideSavesNothing()
    }

    /** The same drag let go near the top: back at its height, and the save the user asked for lands. */
    @Test fun aFormThatSpringsBackWithItsFieldInUseRestsAndSaves() {
        saveWithItsCheckOut(fieldInUse = true); val rest = sheetTop()!!
        letGo(0.30f); slideScale(1); Thread.sleep(4_000)
        assertEquals("the sheet is parked", rest, sheetTop() ?: -1f, 4f)
        models.release(); until("\"save\" on a form at rest saved nothing", 10_000) { saved == 1 }
    }
}
