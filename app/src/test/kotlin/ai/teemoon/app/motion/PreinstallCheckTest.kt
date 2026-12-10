// The pre-install check (pm 2026-11-30, after the iOS coconut port: the keyboard covered the composer, the title bar's
// menu and settings were gone, the status bar overlapped the banner). Every theme (the coconut can drawing its poster)
// × dark and light, a short chat with text in the composer, under a Pixel's bars (24 dp status, 48 dp gesture nav), with
// the keyboard up and down. Asserted, not only drawn: the composer and send above the keyboard; the chats and settings
// controls present, inside the window and below the status bar; nothing readable inside the status bar; the jump
// character present and ≥48 dp with the keyboard up. The images and a contact sheet go to TEEMOON_PREINSTALL_OUT when set.
// Robolectric with native graphics (the bounds are the layout's own), in the motion package's JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.Themes
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xxhdpi", application = android.app.Application::class)
class PreinstallCheckTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val statusDp = 24f
    private val navDp = 48f
    /** The keyboard's inset as the system reports it: its own height and the gesture bar under it. */
    private val imeDp = 300f + navDp

    private var theme by mutableStateOf(Themes.TEEMOON)
    private var dark by mutableStateOf(true)
    private var round by mutableStateOf(0)
    private var vm: ChatViewModel? = null

    private fun newChat(): ChatViewModel {
        val m = ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT })
        val now = 1_756_900_000_000L
        m.restore(listOf(
            MessageEntity("u0", "t1", "user", "how long does the check take?", now),
            MessageEntity("a0", "t1", "assistant", "About 70% of it is the hardware report, which takes 2–3 seconds; the rest is the signature check.", now + 1_000)))
        return m
    }

    private fun insets(ime: Boolean) {
        val d = rule.activity.resources.displayMetrics.density
        val b = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, (statusDp * d).toInt(), 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, (navDp * d).toInt()))
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, if (ime) (imeDp * d).toInt() else 0))
            .setVisible(WindowInsetsCompat.Type.ime(), ime).build()
        rule.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(rule.activity.window.decorView, b) }
    }

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private fun bounds(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()

    @Test fun everyThemeBothModesKeyboardUpAndDown() {
        rule.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
        vm = newChat()
        rule.mainClock.autoAdvance = false
        rule.setContent { key(round) { val m = vm!!
            TeemoonTheme(theme = theme, dark = dark) {
                ChatScreen(focusOnEmpty = false, vm = m, title = "the lease", hasProvider = true, onOpenSettings = {}, onBack = {}, webSearchState = WebSearchChipState.OFF,
                    whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
            }
        } }
        val out = System.getenv("TEEMOON_PREINSTALL_OUT")?.let { java.io.File(it).apply { mkdirs() } }
        val shots = linkedMapOf<String, android.graphics.Bitmap>()
        val failures = mutableListOf<String>()
        for (t in Themes.all) for (d in listOf(true, false)) for (ime in listOf(false, true)) {
            val name = "${t.id.stored}_${if (d) "dark" else "light"}_${if (ime) "ime" else "noime"}"
            vm = newChat(); rule.runOnIdle { theme = t; dark = d; round++ }
            step(600); insets(ime); step(600)
            rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput("and the deposit?")
            insets(ime); step(1_200)
            fun check(ok: Boolean, what: String) { if (!ok) failures += "$name: $what" }
            val root = rule.onRoot().getBoundsInRoot()
            val windowH = root.bottom.value
            val imeTop = windowH - (if (ime) imeDp else navDp)
            val send = bounds("chat.send"); val panel = bounds("chat.panel")
            check(send.bottom.value <= imeTop + 0.5f, "send's bottom ${send.bottom} is below ${imeTop}dp (the ${if (ime) "keyboard" else "gesture bar"})")
            check(panel.bottom.value <= imeTop + 0.5f, "the composer's bottom ${panel.bottom} is below ${imeTop}dp")
            for (cd in listOf("chats", "settings")) {
                val n = rule.onAllNodesWithContentDescription(cd, useUnmergedTree = true).fetchSemanticsNodes()
                check(n.isNotEmpty(), "no \"$cd\" control")
                n.firstOrNull()?.boundsInRoot?.let { b -> val dd = rule.density.density
                    check(b.top / dd >= statusDp - 0.5f && b.bottom / dd <= windowH && b.left >= 0f && b.right / dd <= root.right.value + 0.5f, "\"$cd\" at ${b.top / dd}..${b.bottom / dd}dp, outside the window or under the status bar") }
            }
            // nothing readable inside the status bar
            val dd = rule.density.density
            rule.onAllNodes(androidx.compose.ui.test.hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
                .filter { it.boundsInRoot.height > 0f && it.boundsInRoot.bottom > 0f }
                .forEach { n -> check(n.boundsInRoot.top / dd >= statusDp - 0.5f, "\"${n.config.getOrNull(SemanticsProperties.Text)?.joinToString()?.take(30)}\" starts at ${n.boundsInRoot.top / dd}dp, inside the status bar") }
            if (ime) {
                val c = rule.onAllNodesWithTag("chat.jumpCharacter", useUnmergedTree = true).fetchSemanticsNodes()
                check(c.size == 1, "no jump character with the keyboard up")
                c.firstOrNull()?.boundsInRoot?.let { b -> check(b.width / dd >= 47.9f && b.height / dd >= 47.9f, "the jump character's target is ${b.width / dd} × ${b.height / dd}dp") }
            }
            // the character is SEEN, not only present: its drawing's own pixels show above the panel (the coconut was once drawn
            // under the v4 poster's red panel, a node with nothing visible)
            val seen = characterSeen(t)
            check(seen >= 0.4f, "the character's drawing shows ${(seen * 100).toInt()}% of its pixels above the panel (covered or off its place)")
            if (out != null) {
                val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
                java.io.File(out, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                shots[name] = android.graphics.Bitmap.createScaledBitmap(bmp, bmp.width / 4, bmp.height / 4, true)
            }
        }
        if (out != null && shots.isNotEmpty()) sheet(out, shots)
        assertTrue("the pre-install check:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * The share of the character's opaque pixels, above the composer panel's top, that the screen shows in the drawing's own
     * colour: the drawable rendered alone at the drawn size, compared pixel for pixel with the capture (a few pixels of
     * vertical slack for a mascot's bob). Under 0.4: something covers it, or it is not where its node says.
     */
    private fun characterSeen(t: ai.teemoon.app.ThemeSpec): Float {
        val jump = t.character ?: return 1f
        val tag = if (t.characterIsMascot) "theme.mascot" else "chat.jumpCharacter.art"
        val node = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().firstOrNull() ?: return 0f
        val r = node.boundsInRoot; val panelTop = rule.onNodeWithTag("chat.panel", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        val screen = rule.onRoot().captureToImage().asAndroidBitmap()
        val w = r.width.toInt(); val h = r.height.toInt()
        if (w <= 0 || h <= 0) return 0f
        val alone = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        androidx.core.content.ContextCompat.getDrawable(rule.activity, jump.drawable)!!.apply { setBounds(0, 0, w, h); draw(android.graphics.Canvas(alone)) }
        var best = 0f
        for (dy in -12..12 step 2) {
            var opaque = 0; var match = 0
            for (y in 0 until h step 2) { val sy = (r.top + y + dy).toInt(); if (sy < 0 || sy >= screen.height || sy >= panelTop) continue
                for (x in 0 until w step 2) { val sx = (r.left + x).toInt(); if (sx < 0 || sx >= screen.width) continue
                    val a = alone.getPixel(x, y); if (android.graphics.Color.alpha(a) < 250) continue
                    opaque++
                    val b = screen.getPixel(sx, sy)
                    val d = kotlin.math.abs(android.graphics.Color.red(a) - android.graphics.Color.red(b)) + kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)) + kotlin.math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b))
                    if (d < 60) match++ } }
            if (opaque > 20) best = maxOf(best, match.toFloat() / opaque)
        }
        return best
    }

    /** One row per theme: dark without and with the keyboard, then light. */
    private fun sheet(out: java.io.File, shots: Map<String, android.graphics.Bitmap>) {
        val w = shots.values.first().width; val h = shots.values.first().height; val label = 28; val gap = 8
        val cols = 4; val rows = Themes.all.size
        val sheet = android.graphics.Bitmap.createBitmap(cols * (w + gap) + gap, rows * (h + label + gap) + gap, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(sheet); c.drawColor(android.graphics.Color.rgb(128, 128, 128))
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.WHITE; textSize = 20f; isAntiAlias = true }
        for ((r, t) in Themes.all.withIndex()) for ((col, k) in listOf("dark_noime", "dark_ime", "light_noime", "light_ime").withIndex()) {
            val name = "${t.id.stored}_$k"; val b = shots[name] ?: continue
            val x = gap + col * (w + gap); val y = gap + r * (h + label + gap)
            c.drawText(name, x.toFloat(), (y + 20).toFloat(), paint)
            c.drawBitmap(b, x.toFloat(), (y + label).toFloat(), null)
        }
        java.io.File(out, "sheet.png").outputStream().use { sheet.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

}
