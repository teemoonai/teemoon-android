// The axes' render proof (pm 2026-11-30): the two test-only themes (AxisThemes: nap cat with the POSTER layout and BANNER
// title; the coconut can's palette with the STICKER title, a rounded shape and the PLAIN layout) beside their bases, through
// the same code as every theme — zero theme-specific code. The main screens under a Pixel's bars (24 dp status, 48 dp
// gesture nav), dark and light: the chat with the keyboard down and up, the empty chat, the chats list, settings and
// appearance. Asserted as PreinstallCheckTest asserts (from install/120-coconut-dev-2): the composer and send above the
// keyboard; the chat's controls present, inside the window and below the status bar; nothing readable inside the status bar;
// the jump character present, its target ≥ 48 dp, and its drawing's own pixels showing above the panel. The images and two
// contact sheets (dark, light) go to TEEMOON_AXES_OUT when set. Robolectric with native graphics, the motion package's JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.AppearanceSettingsScreen
import ai.teemoon.app.AxisThemes
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.InMemoryPrefs
import ai.teemoon.app.LocalMoonDate
import ai.teemoon.app.SettingsRootScreen
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThemeSpec
import ai.teemoon.app.Themes
import ai.teemoon.app.ThreadsScreen
import ai.teemoon.app.TrustUi112Fixtures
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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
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
class ThemeAxesRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val statusDp = 24f
    private val navDp = 48f
    private val imeDp = 300f + navDp

    private enum class Screen(val key: String) { CHAT("chat"), CHAT_IME("chat_ime"), EMPTY("empty"), LIST("chats-list"), SETTINGS("settings"), APPEARANCE("appearance") }

    /** Each test theme beside its base: the rows of the contact sheets. */
    private val rows: List<Pair<String, ThemeSpec>> = listOfNotNull("nap cat" to Themes.NAP_CAT, "nap cat poster" to AxisThemes.NAP_CAT_POSTER,
        ai.teemoon.app.LaterInTests.coconutCan?.let { "coconut can" to it }, AxisThemes.COCONUT_STICKER?.let { "coconut sticker" to it })

    private var theme by mutableStateOf(Themes.TEEMOON)
    private var dark by mutableStateOf(true)
    private var screen by mutableStateOf(Screen.CHAT)
    private var round by mutableStateOf(0)
    private var vm: ChatViewModel? = null

    /** A reply that wears every reply treatment: a lead sentence, numbers and bold, a heading, a list, inline code and a quote. */
    private val reply = "About 70% of it is the hardware report, which takes 2–3 seconds; the rest is the signature check.\n\n" +
        "## the steps\n\n- read the **report** (4 parts)\n- check the `signature`\n\n> verified on 26 nov"

    private fun newChat(empty: Boolean): ChatViewModel {
        val m = ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT })
        val now = 1_756_900_000_000L
        m.restore(if (empty) emptyList() else listOf(
            MessageEntity("u0", "t1", "user", "how long does the check take?", now),
            MessageEntity("a0", "t1", "assistant", reply, now + 1_000, generatingTimeMs = 4_300)))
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

    @Test fun theTestThemesRenderEveryMainScreenThroughTheSameCode() {
        rule.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
        vm = newChat(empty = false)
        rule.mainClock.autoAdvance = false
        val f = TrustUi112Fixtures
        rule.setContent { key(round) { val m = vm!!
            TeemoonTheme(theme = theme, dark = dark) {
                CompositionLocalProvider(LocalMoonDate provides java.time.LocalDate.of(2026, 11, 14)) {
                    when (screen) {
                        Screen.CHAT, Screen.CHAT_IME, Screen.EMPTY ->
                            ChatScreen(focusOnEmpty = false, vm = m, title = "the lease", hasProvider = true, onOpenSettings = {}, onBack = {}, webSearchState = WebSearchChipState.OFF,
                                whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                        Screen.LIST -> ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now })
                        Screen.SETTINGS -> SettingsRootScreen(managedCount = 2, developerMode = true, onSetDeveloperMode = {}, onOpenAppearance = {}, onOpenChats = {}, onOpenSearch = {},
                            onOpenPlaces = {}, onOpenCredits = {}, onBack = {})
                        Screen.APPEARANCE -> AppearanceSettingsScreen(AppSettings(InMemoryPrefs()).apply { appTheme = theme.id }, onBack = {})
                    }
                }
            }
        } }
        val out = System.getenv("TEEMOON_AXES_OUT")?.let { java.io.File(it).apply { mkdirs() } }
        val shots = linkedMapOf<String, android.graphics.Bitmap>()
        val failures = mutableListOf<String>()
        for ((label, t) in rows) for (d in listOf(true, false)) for (s in Screen.entries) {
            val name = "${label.replace(' ', '-')}_${if (d) "dark" else "light"}_${s.key}"
            val ime = s == Screen.CHAT_IME
            vm = newChat(empty = s == Screen.EMPTY); rule.runOnIdle { theme = t; dark = d; screen = s; round++ }
            step(600); insets(ime); step(1_200)
            fun check(ok: Boolean, what: String) { if (!ok) failures += "$name: $what" }
            val root = rule.onRoot().getBoundsInRoot()
            val windowH = root.bottom.value
            val dd = rule.density.density
            // nothing readable inside the status bar, on any screen
            rule.onAllNodes(androidx.compose.ui.test.hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
                .filter { it.boundsInRoot.height > 0f && it.boundsInRoot.bottom > 0f }
                .forEach { n -> check(n.boundsInRoot.top / dd >= statusDp - 0.5f, "\"${n.config.getOrNull(SemanticsProperties.Text)?.joinToString()?.take(30)}\" starts at ${n.boundsInRoot.top / dd}dp, inside the status bar") }
            when (s) {
                Screen.CHAT, Screen.CHAT_IME, Screen.EMPTY -> {
                    val imeTop = windowH - (if (ime) imeDp else navDp)
                    val send = bounds("chat.send"); val panel = bounds("chat.panel")
                    check(send.bottom.value <= imeTop + 0.5f, "send's bottom ${send.bottom} is below ${imeTop}dp")
                    check(panel.bottom.value <= imeTop + 0.5f, "the composer's bottom ${panel.bottom} is below ${imeTop}dp")
                    for (cd in listOf("chats", "settings")) {
                        val n = rule.onAllNodesWithContentDescription(cd, useUnmergedTree = true).fetchSemanticsNodes()
                        check(n.isNotEmpty(), "no \"$cd\" control")
                        n.firstOrNull()?.boundsInRoot?.let { b ->
                            check(b.top / dd >= statusDp - 0.5f && b.bottom / dd <= windowH && b.left >= 0f && b.right / dd <= root.right.value + 0.5f, "\"$cd\" at ${b.top / dd}..${b.bottom / dd}dp, outside the window or under the status bar") }
                    }
                    val c = rule.onAllNodesWithTag("chat.jumpCharacter", useUnmergedTree = true).fetchSemanticsNodes()
                    check(c.size == 1, "no jump character")
                    c.firstOrNull()?.boundsInRoot?.let { b -> check(b.width / dd >= 47.9f && b.height / dd >= 47.9f, "the jump character's target is ${b.width / dd} × ${b.height / dd}dp") }
                    val seen = characterSeen(t)
                    check(seen >= 0.4f, "the character's drawing shows ${(seen * 100).toInt()}% of its pixels above the panel")
                }
                Screen.LIST -> {
                    val n = rule.onAllNodesWithTag("chats.search", useUnmergedTree = true).fetchSemanticsNodes()
                    check(n.isNotEmpty(), "no search field")
                    n.firstOrNull()?.boundsInRoot?.let { b -> check(b.bottom / dd <= windowH - navDp + 0.5f, "the search field's bottom ${b.bottom / dd}dp is under the gesture bar") }
                }
                Screen.SETTINGS, Screen.APPEARANCE -> check(rule.onAllNodes(hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(), "no control")
            }
            if (out != null) {
                val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
                java.io.File(out, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                shots[name] = android.graphics.Bitmap.createScaledBitmap(bmp, bmp.width / 4, bmp.height / 4, true)
            }
        }
        if (out != null && shots.isNotEmpty()) for (mode in listOf("dark", "light")) sheet(out, shots, mode)
        assertTrue("the axes' render check:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /** As PreinstallCheckTest's: the share of the character's opaque pixels, above the panel's top, the screen shows in its own colour. */
    private fun characterSeen(t: ThemeSpec): Float {
        val ch = t.character ?: return 1f
        val tag = if (t.characterIsMascot) "theme.mascot" else "chat.jumpCharacter.art"
        val node = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().firstOrNull() ?: return 0f
        val r = node.boundsInRoot; val panelTop = rule.onNodeWithTag("chat.panel", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        val screen = rule.onRoot().captureToImage().asAndroidBitmap()
        val w = r.width.toInt(); val h = r.height.toInt()
        if (w <= 0 || h <= 0) return 0f
        val alone = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        androidx.core.content.ContextCompat.getDrawable(rule.activity, ch.drawable)!!.apply { setBounds(0, 0, w, h); draw(android.graphics.Canvas(alone)) }
        var best = 0f
        for (dy in -12..12 step 2) {
            var opaque = 0; var match = 0
            for (y in 0 until h step 2) { val sy = (r.top + y + dy).toInt(); if (sy < 0 || sy >= screen.height || sy >= panelTop) continue
                for (x in 0 until w step 2) { val sx = (r.left + x).toInt(); if (sx < 0 || sx >= screen.width) continue
                    val a = alone.getPixel(x, y); if (android.graphics.Color.alpha(a) < 250) continue
                    opaque++
                    val b = screen.getPixel(sx, sy)
                    val dist = kotlin.math.abs(android.graphics.Color.red(a) - android.graphics.Color.red(b)) + kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)) + kotlin.math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b))
                    if (dist < 60) match++ } }
            if (opaque > 20) best = maxOf(best, match.toFloat() / opaque)
        }
        return best
    }

    /** One sheet per mode: a row per theme (each test theme under its base), a column per screen. */
    private fun sheet(out: java.io.File, shots: Map<String, android.graphics.Bitmap>, mode: String) {
        val w = shots.values.first().width; val h = shots.values.first().height; val label = 28; val gap = 8
        val cols = Screen.entries.size
        val sheet = android.graphics.Bitmap.createBitmap(cols * (w + gap) + gap, rows.size * (h + label + gap) + gap, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(sheet); c.drawColor(android.graphics.Color.rgb(128, 128, 128))
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.WHITE; textSize = 20f; isAntiAlias = true }
        for ((r, row) in rows.withIndex()) for ((col, s) in Screen.entries.withIndex()) {
            val name = "${row.first.replace(' ', '-')}_${mode}_${s.key}"; val b = shots[name] ?: continue
            val x = gap + col * (w + gap); val y = gap + r * (h + label + gap)
            c.drawText(name, x.toFloat(), (y + 20).toFloat(), paint)
            c.drawBitmap(b, x.toFloat(), (y + label).toFloat(), null)
        }
        java.io.File(out, "sheet_$mode.png").outputStream().use { sheet.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
}
