// The title pill stays inside the chat's top bar at the largest text (pm 2026-12-05, from iOS: on an iPhone SE at AX XXXL the
// trust caption's wrap made the pill three lines tall and pushed it up into the status-bar clock, pill y 15.5 against the bar's
// 20; iOS, TitlePillSEClipUITests). Here: the whole chat at 320 and 360 dp, the default size and 200%, dark and light,
// under a Pixel's 24 dp status bar, with the longest caption the pill draws ("verification failed — sending blocked", the hard
// block) and the sealed-unconfirmed one ("encrypted · hardware not confirmed", the caption that first wrapped,
// TitlePillCaptionWrapsTest) and "not end-to-end encrypted" (its hyphens decide where it wraps). Asserted: the pill wholly
// inside the title bar and below the status bar (Android's bar grows DOWN from the status-bar inset, ChatScreen's
// statusBarsPadding, where iOS's fixed-height bar centred the taller pill and it rose into the clock), the caption drawn whole
// (never cut or ellipsized), and the title bar's own top at the inset. Prints the numbers per case (PILLFIT lines); crops of the
// bar go to TEEMOON_PILLFIT_OUT when set. Robolectric, native graphics, the motion check's JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.SendGateFixtures
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.TrustSnapshot
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.TrustChipMode
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TitlePillTopBarFitTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** Long enough to ellipsize in the pill at 200% on both widths: TalkBack must still read all of it. */
    private val longTitle = "lisbon weekend plan with the kids and their grandparents"
    private val statusDp = 24f
    private val navDp = 48f

    private var trust by mutableStateOf<TrustSnapshot?>(null)
    private var dark by mutableStateOf(true)
    private var scale by mutableStateOf(1f)
    private var round by mutableStateOf(0)

    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    /** The hard block: NVIDIA's genuine rejection (not an unreachable NRAS, which is soft). */
    private val hardBlock: (ai.teemoon.confidential.ConfidentialSession) -> Unit = { it.gpuAttestation = NrasVerification.Failed("nvidia rejected the gpu evidence") }

    private fun insets() {
        val d = rule.activity.resources.displayMetrics.density
        val b = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, (statusDp * d).toInt(), 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, (navDp * d).toInt())).build()
        rule.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(rule.activity.window.decorView, b) }
    }

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-xhdpi", application = android.app.Application::class)
    fun thePillFitsTheBarAt320dp() = check(320)

    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi", application = android.app.Application::class)
    fun thePillFitsTheBarAt360dp() = check(360)

    private fun check(width: Int) {
        val hard = SendGateFixtures.snapshot(hardBlock)
        assertEquals("the fixture is the hard block", TrustChipMode.HARD_BLOCK, hard.chip.mode)
        val sealed = SendGateFixtures.snapshot(SendGateFixtures.nvidiaOutage)
        val plain = SendGateFixtures.snapshot { it.lastRequestUsedE2EE = true; it.gpuAttestation = NrasVerification.Inconclusive("NRAS unreachable"); it.tlsAttestation = null }
        val snapshots = listOf("hard" to hard, "sealed" to sealed, "degraded" to plain).distinctBy { it.second.chip.label }

        rule.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
        rule.mainClock.autoAdvance = false
        trust = hard
        rule.setContent { key(round) { val t = trust
            TeemoonTheme(dark = dark) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    ChatScreen(focusOnEmpty = false, vm = androidx.compose.runtime.remember { ChatViewModel(provider = { Provider.nearAI }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }) },
                        title = longTitle, renameTo = longTitle, onRename = {}, trust = t, hasProvider = true, onOpenSettings = {}, onBack = {},
                        webSearchState = WebSearchChipState.OFF, whereModel = "glm-5.3", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                }
            }
        } }
        val out = System.getenv("TEEMOON_PILLFIT_OUT")?.let { java.io.File(it).apply { mkdirs() } }
        val failures = ArrayList<String>()
        for ((name, t) in snapshots) for (s in listOf(1f, 2f)) for (d in listOf(true, false)) {
            rule.runOnIdle { trust = t; scale = s; dark = d; round++ }
            step(600); insets(); step(1_200)
            val label = "${width}dp ×$s ${if (d) "dark" else "light"} $name"
            val dd = rule.density.density
            fun dp(px: Float) = px / dd
            val bar = rule.onAllNodes(hasTestTag("chat.titleBar"), useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
            val pill = rule.onAllNodes(hasTestTag("chat.titleBlock"), useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
            val cap = rule.onAllNodes(hasTestTag("chat.trustChip"), useUnmergedTree = true).fetchSemanticsNodes().single()
            val drawn = cap.config[SemanticsProperties.Text].joinToString("") { it.text }
            val layouts = mutableListOf<TextLayoutResult>()
            cap.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            val layout = layouts.single()
            val lines = 0 until layout.lineCount
            val cut = layout.didOverflowHeight || lines.any { layout.isLineEllipsized(it) } || layout.getLineEnd(layout.lineCount - 1, visibleEnd = true) < drawn.length
            println("PILLFIT $label: status ${statusDp}dp, bar ${"%.1f".format(dp(bar.top))}..${"%.1f".format(dp(bar.bottom))}dp, pill ${"%.1f".format(dp(pill.top))}..${"%.1f".format(dp(pill.bottom))}dp " +
                "(${"%.1f".format(dp(pill.height))} tall, ${"%.1f".format(dp(pill.width))} wide), caption ${layout.lineCount} line(s) \"$drawn\"")
            fun fail(ok: Boolean, what: String) { if (!ok) failures += "$label: $what" }
            fail(dp(bar.top) >= statusDp - 0.5f, "the title bar starts at ${dp(bar.top)}dp, inside the ${statusDp}dp status bar")
            fail(dp(pill.top) >= statusDp - 0.5f, "the pill's top ${dp(pill.top)}dp is inside the ${statusDp}dp status bar")
            fail(pill.top >= bar.top - 0.5f && pill.bottom <= bar.bottom + 0.5f, "the pill ${dp(pill.top)}..${dp(pill.bottom)}dp is not inside the bar ${dp(bar.top)}..${dp(bar.bottom)}dp")
            fail(pill.left >= -0.5f && pill.right <= width * dd + 0.5f, "the pill ${dp(pill.left)}..${dp(pill.right)}dp leaves the ${width}dp screen")
            fail(drawn.replace('‑', '-') == t.chip.label.replace('‑', '-'), "drew \"$drawn\", the verdict says \"${t.chip.label}\"")
            // TalkBack (pm 2026-12-05: no cap, no tooltip, PROVIDED the pill already reads whole): the title block's merged
            // semantics carry the FULL title, unellipsized, and the caption as the verdict's plain text (ASCII "end-to-end",
            // DrawnTrustCaption, 8a1320b8), and the long-press that opens rename is still its action
            val block = rule.onAllNodes(hasTestTag("chat.titleBlock")).fetchSemanticsNodes().single().config
            val spoken = (block.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + block.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString(" | ")
            fail(spoken.contains(longTitle), "TalkBack's title block lacks the full title: \"$spoken\"")
            fail(spoken.contains(t.chip.label) && !spoken.contains('\u2011'), "TalkBack's title block lacks the plain caption \"${t.chip.label}\": \"$spoken\"")
            fail(block.getOrNull(SemanticsActions.OnLongClick) != null, "the title block lost its long-press (rename)")
            if (s == 2f) {
                val titleNode = rule.onAllNodes(androidx.compose.ui.test.hasText(longTitle), useUnmergedTree = true).fetchSemanticsNodes().single()
                val tl = mutableListOf<TextLayoutResult>(); titleNode.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(tl)
                fail(tl.single().isLineEllipsized(0), "the title is not ellipsized at 200% (the TalkBack check reads nothing)")
            }
            fail(!cut, "the caption is cut: ${layout.lineCount} line(s), ellipsized ${lines.map { layout.isLineEllipsized(it) }}")
            fail(cap.boundsInRoot.top >= pill.top - 0.5f && cap.boundsInRoot.bottom <= pill.bottom + 0.5f, "the caption ${dp(cap.boundsInRoot.top)}..${dp(cap.boundsInRoot.bottom)}dp leaves the pill")
            if (out != null && name == "hard" && s == 2f) {
                val img = rule.onRoot().captureToImage().asAndroidBitmap()
                val h = minOf(img.height, (bar.bottom + 16 * dd).toInt())
                val crop = android.graphics.Bitmap.createBitmap(img, 0, 0, img.width, h)
                java.io.File(out, "pillfit_${width}dp_fs2_${if (d) "dark" else "light"}_hard.png").outputStream().use { crop.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        assertEquals("the title pill outside its bar, or its caption cut", emptyList<String>(), failures)
    }
}
