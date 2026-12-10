// The maintainer 2026-12-03 (testing the dev install 2959b997): "Character shrinks when keyboard showing". pm's rule (2026-12-03): the
// character's size never changes when the keyboard opens or closes. The maintainer 2026-12-05: "the moon icon (and perhaps others) is
// still oversized when the keyboard is showing" (the empty chat's 118/96dp with the keyboard up): pm 2026-12-05, one size
// everywhere, so the empty chat draws the chat's size too, keyboard down and up, and nothing resizes anywhere.
// Every shown character, on an empty and a long chat, font 1.0 and 2.0, keyboard down and up (260 and 340 dp): the drawn
// size (dp) and the part above the composer's top edge (dp, and its share of the drawing), the table printed; with
// TEEMOON_KBD_EVIDENCE=<dir> each down/up pair is also saved, cropped round the composer's corner (TEEMOON_KBD_LIGHT=1: in light).
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThemeLayout
import ai.teemoon.app.ThemeSpec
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.toSize
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xhdpi", application = android.app.Application::class)
class KeyboardSizeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val reply = "A trusted execution environment keeps the model's work sealed inside the processor, so the operator sees ciphertext going in and out."
    private data class Case(val theme: ThemeSpec, val scale: Float, val empty: Boolean, val n: Int)
    private var case by mutableStateOf<Case?>(null)
    private var n = 0

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private fun show(theme: ThemeSpec, scale: Float, empty: Boolean) {
        if (n == 0) {
            rule.mainClock.autoAdvance = false
            rule.runOnUiThread { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
            rule.setContent {
                val c = case ?: return@setContent
                key(c.n) {
                    val vm = androidx.compose.runtime.remember { ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }).apply {
                        val now = 1_756_900_000_000L
                        restore(if (c.empty) emptyList() else (0 until 8).flatMap { i -> listOf(MessageEntity("u$i", "t1", "user", "question ${i + 1}", now + i * 2_000), MessageEntity("a$i", "t1", "assistant", reply, now + i * 2_000 + 1_000)) })
                    } }
                    TeemoonTheme(theme = c.theme, dark = System.getenv("TEEMOON_KBD_LIGHT") == null) {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, c.scale)) {
                            ChatScreen(focusOnEmpty = false, vm = vm, title = "a long chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                                whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                        }
                    }
                }
            }
        }
        rule.runOnIdle { case = Case(theme, scale, empty, ++n) }
        step(3_300)
    }

    private fun node(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    private fun SemanticsNode.box() = layoutInfo.coordinates.let { c -> Rect(c.positionInRoot(), c.size.toSize()) }
    private fun art(theme: ThemeSpec) = node(if (theme.characterIsMascot) "theme.mascot" else "chat.jumpCharacter.art")
    private fun surface(theme: ThemeSpec) = node(if (theme.layout == ThemeLayout.POSTER) "poster.composer" else "chat.panel")

    /** The 1.2.0 characters: every shown theme (seven since the cloud sheep left 1.2.0, 2026-12-03). */
    private val shown get() = Themes.all

    private data class Seen(val size: Float, val above: Float) { val share get() = above / size }

    @Test fun theKeyboardNeverChangesTheCharacter() {
        val dir = System.getenv("TEEMOON_KBD_EVIDENCE")?.let { java.io.File(it).apply { mkdirs() } }
        val failures = ArrayList<String>(); val table = ArrayList<String>()
        val longRest = HashMap<Pair<ThemeSpec, Float>, Seen>()
        for (theme in shown) for (scale in listOf(1f, 2f)) for (empty in listOf(false, true)) {
            show(theme, scale, empty)
            val d = rule.density.density
            fun measure(): Seen { val box = art(theme).box(); return Seen(box.height / d, (surface(theme).boundsInRoot.top - box.top) / d) }
            fun frame(): android.graphics.Bitmap { val f = rule.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap(); val top = (surface(theme).boundsInRoot.top - 160 * d).toInt().coerceAtLeast(0)
                return android.graphics.Bitmap.createBitmap(f, f.width / 2, top, f.width / 2, minOf(f.height - top, (260 * d).toInt())) }
            val rest = measure(); val restFrame = if (dir != null && scale == 1f) frame() else null
            // one size everywhere (pm 2026-12-05): the empty chat's character is the long chat's, drawn size and part above the edge
            if (!empty) longRest[theme to scale] = rest
            else longRest[theme to scale]?.let { l -> if (kotlin.math.abs(l.size - rest.size) > 0.5f || kotlin.math.abs(l.above - rest.above) > 0.5f)
                failures += "${theme.name} ${scale}× empty chat: drawn ${"%.1f".format(rest.size)} dp, ${"%.1f".format(rest.above)} above vs the chat's ${"%.1f".format(l.size)} dp, ${"%.1f".format(l.above)} above" }
            for (kb in listOf(260f, 340f)) try {
                val k = ScriptedKeyboard(rule.activity, heightDp = kb); k.show(atMs = -1_000); k.apply(0); step(600)
                val up = measure()
                val where = "${theme.name} ${scale}× ${if (empty) "empty" else "long"} keyboard ${kb.toInt()}dp"
                table += "$where: down ${"%.1f".format(rest.size)} dp, ${"%.1f".format(rest.above)} dp above (${"%.2f".format(rest.share)}) | up ${"%.1f".format(up.size)} dp, ${"%.1f".format(up.above)} dp above (${"%.2f".format(up.share)})"
                // identical, both ways: the drawn size, and its top (the part above the composer's edge, which the keyboard lifts with it)
                if (kotlin.math.abs(up.size - rest.size) > 0.5f) failures += "$where: drawn ${"%.1f".format(up.size)} dp up vs ${"%.1f".format(rest.size)} dp down"
                if (kotlin.math.abs(up.above - rest.above) > 0.5f) failures += "$where: ${"%.1f".format(up.above)} dp above the edge up vs ${"%.1f".format(rest.above)} dp down"
                if (restFrame != null && kb == 340f) {
                    val upFrame = frame(); val gap = (8 * d).toInt()
                    val pair = android.graphics.Bitmap.createBitmap(restFrame.width + gap + upFrame.width, maxOf(restFrame.height, upFrame.height), android.graphics.Bitmap.Config.ARGB_8888)
                    android.graphics.Canvas(pair).apply { drawColor(android.graphics.Color.MAGENTA); drawBitmap(restFrame, 0f, 0f, null); drawBitmap(upFrame, (restFrame.width + gap).toFloat(), 0f, null) }
                    java.io.File(dir, "${theme.id.stored}_${if (empty) "empty" else "long"}_down-vs-up.png").outputStream().use { pair.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                }
            } finally { ScriptedKeyboard(rule.activity, heightDp = 0f).apply(0); step(400) }
        }
        println("theKeyboardNeverChangesTheCharacter:\n" + table.joinToString("\n"))
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
