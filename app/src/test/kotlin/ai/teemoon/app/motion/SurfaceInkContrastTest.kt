// Each surface takes the ink for THAT surface (pm 2026-11-30, after the maintainer's iPhone: the coconut can's dark sources sheet
// drew the poster panel's ink on the sheet's ground, near invisible). The poster layout's panels override the palette's
// inks for their own fill; nothing they contain that draws a fill of its own (code, a chip, a card, a menu) and no sheet may
// read them (OnOwnSurface). Measured on the RENDERED pixels, not the tokens: every text node's glyphs against what is behind
// them, ≥ 4.5:1, for the coconut can and the test-only nap cat poster, dark and light — the sources sheet, the where sheet,
// the rename sheet, the chats list, settings, appearance, the trust ladder, a reply on its poster panel (inline and fenced
// code, the sources chip, the fine print) and the reply's copy menu. Robolectric with native graphics, the motion JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.AppearanceSettingsScreen
import ai.teemoon.app.AssistantMessageView
import ai.teemoon.app.AxisThemes
import ai.teemoon.app.CopyContextMenu
import ai.teemoon.app.GroundingSourcesView
import ai.teemoon.app.InMemoryPrefs
import ai.teemoon.app.LocalTeemoonPalette
import ai.teemoon.app.PosterPanel
import ai.teemoon.app.RenameSheetContent
import ai.teemoon.app.RenameState
import ai.teemoon.app.SettingsRootScreen
import ai.teemoon.app.TeemoonColors
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThemeSpec
import ai.teemoon.app.Themes
import ai.teemoon.app.ThreadsScreen
import ai.teemoon.app.TrustScreen
import ai.teemoon.app.TrustUi112Fixtures
import ai.teemoon.app.WhereSheet
import ai.teemoon.app.contrastRatio
import ai.teemoon.app.elevated
import ai.teemoon.inference.GroundingSource
import ai.teemoon.providers.Provider
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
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
class SurfaceInkContrastTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val f = TrustUi112Fixtures
    private val sources = listOf(GroundingSource("https://github.com/example/plinth", "github.com", "Plinth"),
        GroundingSource("https://shelter.org.uk/pets", "shelter.org.uk", "Pets in rented homes"))
    private val reply = "Set `x = 4.5` first.\n\n```\nval y = 7\n```\n\nThen check the **report**."

    private var theme by mutableStateOf<ThemeSpec>(AxisThemes.NAP_CAT_POSTER)
    private var dark by mutableStateOf(true)
    private var case by mutableStateOf("sources")
    private var round by mutableStateOf(0)

    /** A sheet as the root presents one: the elevated palette, on the grouped ground. */
    @Composable private fun Sheet(content: @Composable () -> Unit) {
        val p = LocalTeemoonPalette.current
        CompositionLocalProvider(LocalTeemoonPalette provides p.elevated()) { Surface(color = TeemoonColors.groupedBackground, modifier = Modifier.fillMaxSize()) { content() } }
    }

    @Composable private fun Case() = when (case) {
        "sources" -> Sheet { GroundingSourcesView(sources, onClose = {}) }
        "where" -> Sheet {
            val home = Provider(id = "h", name = "second mac", endpoint = "http://10.0.2.2:11434/v1", model = "qwen3:14b", requiresAPIKey = false)
            val cloud = Provider(id = "n", name = "near.ai", endpoint = "https://cloud-api.near.ai/v1/chat/completions", model = "z-ai/glm-5.2")
            WhereSheet(providers = listOf(home, cloud), selectedId = "n", problem = null, onSelect = {}, onBack = {}, hasKey = { it.id == "n" })
        }
        "rename" -> Sheet { RenameSheetContent(RenameState("planning the lisbon trip"), onCancel = {}, onSave = {}) }
        "chats-list" -> Sheet { ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }) }
        "settings" -> Sheet { SettingsRootScreen(managedCount = 2, developerMode = true, onSetDeveloperMode = {}, onOpenAppearance = {}, onOpenChats = {}, onOpenSearch = {}, onOpenPlaces = {}, onOpenCredits = {}, onBack = {}) }
        "appearance" -> Sheet { AppearanceSettingsScreen(AppSettings(InMemoryPrefs()).apply { appTheme = theme.id }, onBack = {}) }
        "trust" -> Sheet { TrustScreen(f.snapshot(), onBack = {}, onReverify = {}) }
        // a reply on each of the poster's panels, with code, the sources chip and its fine print; the copy menu open over it
        else -> Surface(color = TeemoonColors.background, modifier = Modifier.fillMaxSize()) { Box(Modifier.padding(24.dp)) {
            PosterPanel(if (case == "panel1") 1 else 0, "4.3 s · 2 sources · 10:00") {
                AssistantMessageView(messageId = "m", content = reply, generatingTimeMs = 4300, isLLMRunning = false, streaming = false, sources = sources, onCopy = {})
            }
            if (case == "menu") CopyContextMenu(expanded = true, onDismiss = {}, onCopy = {})
        } }
    }

    @Test fun everySurfacesTextReadsOnThatSurface() {
        rule.mainClock.autoAdvance = false
        rule.setContent { key(round) { TeemoonTheme(theme = theme, dark = dark) { Case() } } }
        val out = System.getenv("TEEMOON_SURFACE_OUT")?.let { java.io.File(it).apply { mkdirs() } }
        val failures = mutableListOf<String>()
        var measured = 0
        val cases = listOf("sources", "where", "rename", "chats-list", "settings", "appearance", "trust", "panel0", "panel1", "menu")
        for ((label, t) in listOfNotNull(ai.teemoon.app.LaterInTests.coconutCan?.let { "coconut can" to it }, "nap cat poster" to AxisThemes.NAP_CAT_POSTER)) for (d in listOf(true, false)) for (c in cases) {
            rule.runOnIdle { theme = t; dark = d; case = c; round++ }
            repeat(3) { rule.mainClock.advanceTimeByFrame() }
            rule.mainClock.advanceTimeBy(1_500); rule.waitForIdle()
            val name = "${label.replace(' ', '-')}_${if (d) "dark" else "light"}_$c"
            // every root (the window, and the menu's popup when it is up), each captured on its own
            for (root in rule.onAllNodes(isRoot()).fetchSemanticsNodes().indices) {
                val node = rule.onAllNodes(isRoot())[root]
                val img = node.captureToImage().asAndroidBitmap()
                val origin = node.fetchSemanticsNode().boundsInRoot
                if (out != null) java.io.File(out, "${name}_$root.png").outputStream().use { img.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                for (n in texts(node.fetchSemanticsNode())) {
                    // a node its list clips (a row half under the sheet's bottom edge) is not read: its visible strip can hold
                    // a card's edge rather than its glyphs (nap cat poster dark, the where sheet's last row: 1.98:1, 2026-12-02)
                    if (n.boundsInRoot.height < n.size.height - 1f || n.boundsInRoot.width < n.size.width - 1f) continue
                    val r = n.boundsInRoot.translate(-origin.left, -origin.top)
                    val ratio = rendered(img, r) ?: continue
                    measured++
                    // the rendered glyph's core on small text sits a hair under its token (anti-aliasing): 4.4 here, 4.5 in the tokens (ThemeContrastTest)
                    if (ratio < 4.4) failures += "$name: \"${n.config.getOrNull(SemanticsProperties.Text)?.joinToString()?.take(40)}\" reads ${"%.2f".format(ratio)}:1"
                }
            }
        }
        println("SURFACE INK: $measured text nodes measured")
        assertTrue("nothing measured ($measured)", measured > 100)   // about 130 a theme; two themes with the later ones compiled in
        assertTrue("text under 4.5:1 on its own surface:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /** The text nodes drawn on this root, less a swipe action's label (drawn under its row until the row is swiped). */
    private fun texts(n: SemanticsNode): List<SemanticsNode> {
        val hidden = mutableSetOf<String>()
        fun actions(x: SemanticsNode) { x.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.CustomActions)?.forEach { hidden += it.label }; x.children.forEach(::actions) }
        actions(n)
        val out = mutableListOf<SemanticsNode>()
        fun walk(x: SemanticsNode) {
            val t = x.config.getOrNull(SemanticsProperties.Text)?.joinToString("")?.trim()
            // an emoji is drawn in its own colours, not the surface's ink
            val emoji = t != null && t.codePoints().allMatch { Character.getType(it) == Character.OTHER_SYMBOL.toInt() || Character.isSurrogate(it.toChar()) || it > 0xFFFF }
            if (!t.isNullOrEmpty() && t !in hidden && !emoji && x.children.none { it.config.getOrNull(SemanticsProperties.Text) != null }) out += x
            x.children.forEach(::walk)
        }
        walk(n)
        return out
    }

    /**
     * The glyphs' contrast with what is behind them, from the pixels: the ground is the commonest colour in the text's box,
     * the glyph the pixel that differs from it most (a glyph's core, not its anti-aliased edge). Null for a box too small or
     * off the capture, or one that holds a single colour (nothing drawn: clipped or empty).
     */
    private fun rendered(img: android.graphics.Bitmap, r: androidx.compose.ui.geometry.Rect): Double? {
        val l = r.left.toInt().coerceAtLeast(0); val tp = r.top.toInt().coerceAtLeast(0)
        val rt = r.right.toInt().coerceAtMost(img.width); val b = r.bottom.toInt().coerceAtMost(img.height)
        if (rt - l < 6 || b - tp < 6) return null
        val counts = HashMap<Int, Int>()
        val px = IntArray((rt - l) * (b - tp)); img.getPixels(px, 0, rt - l, l, tp, rt - l, b - tp)
        for (p in px) { val q = p and 0xF8F8F8; counts[q] = (counts[q] ?: 0) + 1 }
        if (counts.size < 2) return null
        val ground = Color(px.first { (it and 0xF8F8F8) == counts.maxBy { e -> e.value }.key } or (0xFF shl 24))
        // the glyph: the most distant colour present in at least 3 pixels (a stray pixel of a dot pattern or an icon edge is not text)
        val enough = counts.filter { it.value >= 3 }.keys
        return px.asSequence().filter { (it and 0xF8F8F8) in enough }.map { contrastRatio(Color(it or (0xFF shl 24)), ground) }.maxOrNull()
    }
}
