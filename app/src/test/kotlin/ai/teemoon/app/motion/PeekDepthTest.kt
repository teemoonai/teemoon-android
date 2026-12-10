// The peekers' depth (the maintainer 2026-12-03 via pm: "i think it looks better without paws but still behind composer"; pm's
// DECISION: the first mochi's depth, 78% showing / 22% hidden below the composer's top edge, no paws). The box's share
// (MascotPlacement.PEEK) is not the whole answer: a drawing with a transparent margin in its box hides a different share
// of the ART. Here the share is the drawn art's: its opaque bounds (alpha ≥ 0.5, so the sticker's 0.16 drop shadow and
// the edge's anti-aliasing are not art), rasterised from the drawable (and its part, at rest) as Image draws it (Fit in a
// square box, centred), placed in the real chat's laid-out box, against the composer panel's top edge. Every peeker, in a
// chat with the keyboard down and up: 0.22 ± 0.02 of the art below the edge. And no paws: nothing of a peeker draws in
// front of the composer (its art is laid beneath it), and it has no part below the edge.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.CharacterSeat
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.toSize
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The opaque rows of a drawable drawn Fit into a square box, as fractions of the box's height (top, bottom). */
object ArtBounds {
    private const val N = 1000
    private val cache = HashMap<Int, Pair<Float, Float>>()
    fun of(context: android.content.Context, vararg res: Int): Pair<Float, Float> = res.filter { it != 0 }
        .map { r -> cache.getOrPut(r) { raster(context, r) } }
        .reduce { a, b -> minOf(a.first, b.first) to maxOf(a.second, b.second) }

    private fun raster(context: android.content.Context, res: Int): Pair<Float, Float> {
        val d = androidx.core.content.ContextCompat.getDrawable(context, res)!!
        // Fit, centred: the drawable's own aspect inside the square (all of these are square, but say so)
        val w = d.intrinsicWidth.toFloat(); val h = d.intrinsicHeight.toFloat(); val s = minOf(N / w, N / h)
        val dw = (w * s).toInt(); val dh = (h * s).toInt(); val x0 = (N - dw) / 2; val y0 = (N - dh) / 2
        val bmp = android.graphics.Bitmap.createBitmap(N, N, android.graphics.Bitmap.Config.ARGB_8888)
        d.setBounds(x0, y0, x0 + dw, y0 + dh); d.draw(android.graphics.Canvas(bmp))
        val px = IntArray(N * N); bmp.getPixels(px, 0, N, 0, 0, N, N)
        fun opaque(y: Int) = (0 until N).any { x -> (px[y * N + x] ushr 24) >= 128 }
        val top = (0 until N).first { opaque(it) }; val bottom = (N - 1 downTo 0).first { opaque(it) } + 1
        return top / N.toFloat() to bottom / N.toFloat()
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xhdpi", application = android.app.Application::class)
class PeekDepthTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val reply = "A trusted execution environment keeps the model's work sealed inside the processor, so the operator sees ciphertext going in and out."
    private data class Case(val theme: ThemeSpec, val n: Int, val empty: Boolean = false)
    private var case by mutableStateOf<Case?>(null)
    private var n = 0

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private fun show(theme: ThemeSpec, empty: Boolean = false) {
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
                    TeemoonTheme(theme = c.theme) {
                        ChatScreen(focusOnEmpty = false, vm = vm, title = "a long chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                            whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                    }
                }
            }
        }
        rule.runOnIdle { case = Case(theme, ++n, empty) }
        step(3_300)
    }

    private fun node(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    private fun SemanticsNode.box() = layoutInfo.coordinates.let { c -> Rect(c.positionInRoot(), c.size.toSize()) }
    private fun art(theme: ThemeSpec) = node(if (theme.characterIsMascot) "theme.mascot" else "chat.jumpCharacter.art")
    private fun surface(theme: ThemeSpec) = node(if (theme.layout == ThemeLayout.POSTER) "poster.composer" else "chat.panel")

    private fun drawsAfter(a: SemanticsNode, b: SemanticsNode): Boolean {
        fun path(n: SemanticsNode) = generateSequence(n) { it.parent }.toList().reversed()
        val pa = path(a); val pb = path(b)
        var i = 0
        while (i < pa.size && i < pb.size && pa[i].id == pb[i].id) i++
        val kids = pa[i - 1].children.map { it.id }
        return kids.indexOf(pa[i].id) > kids.indexOf(pb[i].id)
    }

    /** The animals: every peeker but teemoon's moon, which rises deeper (theMoonRisesHalfHidden). */
    private val peekers get() = Themes.all.filter { it.character?.seat == CharacterSeat.PEEK && it.id != Themes.TEEMOON.id }

    @Test fun everyPeekerHidesTwentyTwoPercentOfItsArtBelowTheEdgeKeyboardDownAndUp() {
        assertTrue("no theme peeks", peekers.isNotEmpty())
        depths("everyPeekerHidesTwentyTwoPercentOfItsArtBelowTheEdge", peekers, want = 0.22f, tolerance = 0.02f)
    }

    /**
     * teemoon's full moon (B3, the maintainer 2026-12-03 via pm: "ok lets do b3") rises behind the composer like a moonrise, about 45%
     * of its disc hidden below the edge, keyboard down and up; beneath the composer like the animals.
     */
    // at the mock's size (pm 2026-12-03, "B3 means the mock's size"): 76dp, in a chat and on the empty chat alike (one size
    // everywhere, pm 2026-12-05), keyboard down and up
    @Test fun theMoonRisesHalfHidden() = depths("theMoonRisesHalfHidden", listOf(Themes.TEEMOON), want = 0.45f, tolerance = 0.03f,
        chats = listOf(false, true), sizes = mapOf(false to 76f, true to 76f))

    private fun depths(title: String, themes: List<ThemeSpec>, want: Float, tolerance: Float, chats: List<Boolean> = listOf(false), sizes: Map<Boolean, Float> = emptyMap()) {
        val failures = ArrayList<String>(); val table = ArrayList<String>()
        for (theme in themes) for (empty in chats) for (ime in listOf(false, true)) {
            show(theme, empty)
            val keyboard = ScriptedKeyboard(rule.activity, heightDp = 300f)
            if (ime) { keyboard.show(atMs = -1_000); keyboard.apply(0); step(600) }
            try {
                val d = rule.density.density
                val c = theme.character!!
                val a = art(theme); val p = surface(theme)
                val box = a.box(); val edge = p.boundsInRoot.top
                val (t, b) = ArtBounds.of(rule.activity, c.drawable, c.part)
                val artTop = box.top + t * box.height; val artBottom = box.top + b * box.height
                val hidden = ((artBottom - edge) / (artBottom - artTop)).coerceAtLeast(0f)
                val where = "${theme.name}${if (empty) " empty chat" else ""} ${if (ime) "keyboard up" else "keyboard down"}"
                // the box at its size, keyboard down and up alike (pm 2026-12-03: the keyboard never changes it; pm 2026-12-05: one size, the empty chat's too)
                sizes[empty]?.let { want -> if (kotlin.math.abs(box.height / d - want) > 0.5f) failures += "$where: the box is ${"%.1f".format(box.height / d)} dp, wants $want" }
                table += "$where: box ${"%.1f".format(box.height / d)} dp, art ${"%.3f".format(t)}..${"%.3f".format(b)} of the box, box hidden ${"%.3f".format((box.bottom - edge) / box.height)}, art hidden ${"%.3f".format(hidden)}"
                if (kotlin.math.abs(hidden - want) > tolerance) failures += "$where: ${"%.3f".format(hidden)} of the art is below the edge, wants $want ± $tolerance"
                // no paws: nothing of a peeker draws in front of the composer
                if (drawsAfter(a, p)) failures += "$where: the character draws in front of the composer"
            } finally { if (ime) { ScriptedKeyboard(rule.activity, heightDp = 0f).apply(0); step(400) } }
        }
        println("$title:\n" + table.joinToString("\n"))
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
