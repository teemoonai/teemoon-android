// The gap between a sheet's title row and its first content, held to iOS's (the maintainer on his Pixel, bada4f50, via 2026-12-09:
// "Android sheet does not have padding between title and contents like ios does"; the workspace rule: where the apps differ,
// Android matches iOS without asking). Measured from the bottom of the title row's leading control (close / back / cancel)
// to the first row of the sheet's centre column that is not the sheet's ground (the first card, the picker, the hero's ink).
//
// iOS, measured the same way on native 3x simulator stills of teemoon-ios release/1.1.2 (424e4640 and its ancestors), every
// sheet a NavigationStack with the system inline bar (.navigationBarTitleDisplayMode(.inline)):
//   settings  42.0 pt  the planning notes
//             (close disc y 1290-1419 px, first card 1545; SettingsView.swift:136, a grouped Form with a "you" header)
//   chats     42.0 pt  …/chatlist_teemoon_light.png (the same rows: disc 1290-1419, card 1545; ChatsListView.swift:379)
//   where     15.4 pt  the planning notes (2.736 px/pt: disc 193-309,
//             picker 351; WhereSheetView.swift:289 .contentMargins(.top, 0))
//   model     45.7 pt  the planning notes (back disc 213-334, card 459;
//             ModelDetailView.swift:232, a Form with no header)
//   trust     no native still: TrustLadderView.swift:151 .padding(20) under the bar, as TrustScreen's 20 (not inked here)
//   browser   no native still (ModelBrowserView.swift:80, .searchable): its rest is not held here, only its band (below)
// The incident sheet has no title row (Android-led, the maintainer's pick B), so it has no gap to hold.
package ai.teemoon.app

import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.ModelBrowserDoor
import ai.teemoon.providers.Provider
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import ai.teemoon.chat.ThreadEntity
import org.junit.Assert.assertTrue
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w402dp-h874dp-xxhdpi", application = android.app.Application::class)
class SheetHeaderGapTest {
    @get:Rule val rule = createComposeRule()

    companion object {
        /** iOS's gaps, pt (see the file comment). */
        const val SETTINGS = 42.0f; const val CHATS = 42.0f; const val WHERE = 15.4f; const val MODEL = 45.7f; 
    }

    private fun show(card: Boolean = false, dark: Boolean = true, content: @Composable () -> Unit) {
        rule.setContent {
            TeemoonTheme(dark = dark) {
                Box(Modifier.fillMaxSize().background(Color.Red)) {
                    CompositionLocalProvider(LocalTeemoonPalette provides TeemoonColors.palette.elevated()) {
                        if (card) ModelCardSheet(visible = true, onDismiss = {}) { content() }
                        else IosSheet(visible = true, tops = listOf(SheetDetents.LARGE), onDismiss = {}, grabber = true,
                            containerColor = TeemoonColors.groupedBackground, atRest = true) { content() }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(2_000)
    }

    /** dp from [control]'s bottom to the first centre-band row that is not the ground (a fifth of the band inked). */
    private fun gap(control: Rect): Float {
        val d = rule.density.density
        val sheet = rule.onNodeWithTag("sheet").fetchSemanticsNode().boundsInRoot
        val px = rule.onRoot().captureToImage().toPixelMap()
        val cx = ((sheet.left + sheet.right) / 2).roundToInt(); val half = (60 * d).roundToInt()
        val y0 = control.bottom.roundToInt() + 1
        val ground = px[cx - half, y0]
        fun differs(c: Color) = abs(c.red - ground.red) + abs(c.green - ground.green) + abs(c.blue - ground.blue) > 0.06f
        for (y in y0 until px.height) {
            var inked = 0
            for (x in cx - half until cx + half) if (differs(px[x, y])) inked++
            if (inked > half * 2 / 5) return (y - control.bottom) / d
        }
        error("no content under the header")
    }
    /** The evidence stills (the planning notes): written only when asked for. */
    private fun save(name: String) {
        val dir = System.getenv("SHEET_GAP_SHOT_DIR") ?: return
        val shot = rule.onRoot().captureToImage().asAndroidBitmap()
        java.io.FileOutputStream(java.io.File(dir, "$name.png")).use { shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun byDesc(s: String) = rule.onNodeWithContentDescription(s).fetchSemanticsNode().boundsInRoot

    private fun check(name: String, ios: Float, measured: Float) {
        save(name.replace(' ', '-'))
        println("SheetHeaderGap $name: android ${"%.1f".format(measured)} dp, iOS $ios pt")
        assertEquals("$name: header-to-content gap within 1 dp of iOS's", ios, measured, 1f)
    }

    @Test fun settings() {
        // light: iOS's still is light (the mono section key)
        show(dark = false) { SettingsRootScreen(managedCount = 2, developerMode = true, onSetDeveloperMode = {}, onOpenAppearance = {}, onOpenChats = {}, onOpenSearch = {}, onOpenPlaces = {}, onOpenCredits = {}, onBack = {}) }
        check("settings", SETTINGS, gap(byDesc(A11yLabels.CLOSE_SETTINGS)))
    }

    @Test fun chats() {
        val f = TrustUi112Fixtures
        show(dark = false) { ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }) }
        check("chats", CHATS, gap(byDesc("close")))
    }

    @Test fun where() {
        val home = Provider(id = "h", name = "second mac", endpoint = "http://10.0.2.2:11434/v1", model = "qwen3:14b", requiresAPIKey = false)
        val cloud = Provider(id = "n", name = "near.ai", endpoint = "https://cloud-api.near.ai/v1/chat/completions", model = "z-ai/glm-5.2")
        show { WhereSheet(providers = listOf(home, cloud), selectedId = "n", problem = null, onSelect = {}, onBack = {}, hasKey = { it.id == "n" }) }
        check("where", WHERE, gap(byDesc("close")))
    }

    @Test fun modelCard() {
        val model = KnownModel("google/gemini-4-hydrogen", "Gemini 4 Hydrogen", "Google", "\$1.50/\$7.50", contextWindow = "1M")
        show(card = true) { ModelDetailScreen(model, confidentiality = "proxied", onCopyID = {}, onBack = {}) }
        check("model card", MODEL, gap(byDesc("back")))
    }

    /**
     * Scrolled (the maintainer's pair, the planning notes): the list passes UNDER the
     * header's band — the sheet's ground just under the title row, where the scrolled card used to be cut flat at the bar's
     * edge — and fades out at the band's lower edge and above the search pill instead of stopping at a line.
     */
    @Test fun chatsScrolledPassesUnderTheBands() {
        val f = TrustUi112Fixtures
        val many = (0 until 40).map { i -> ThreadEntity("s$i", "chat number $i", f.now - i * 60_000L) }
        show(dark = false) { ThreadsScreen(many, onOpen = {}, onNew = {}, onClose = {}, previews = emptyMap(), nowMs = { f.now }) }
        rule.onNodeWithTag("threads.list").performScrollToIndex(12)
        rule.mainClock.advanceTimeBy(1_000)
        val d = rule.density.density
        val sheet = rule.onNodeWithTag("sheet").fetchSemanticsNode().boundsInRoot
        val header = rule.onNodeWithTag("sheet.headerBand").fetchSemanticsNode().boundsInRoot
        val pill = rule.onNodeWithTag("sheet.footerBand").fetchSemanticsNode().boundsInRoot
        save("chats-scrolled")
        val px = rule.onRoot().captureToImage().toPixelMap()
        val cx = ((sheet.left + sheet.right) / 2).roundToInt()
        // the ground: the sheet's, above the title (the header's own top edge, over no list row)
        val ground = px[cx, (header.top + 2 * d).roundToInt()]
        fun dist(c: Color) = abs(c.red - ground.red) + abs(c.green - ground.green) + abs(c.blue - ground.blue)
        // a card is under the header at the centre (the list really passes under it): sampled mid-list for its colour
        val card = px[cx, ((header.bottom + pill.top) / 2).roundToInt()]
        assertTrue("the fixture scrolls a card under the header (card $card, ground $ground)", dist(card) > 0.06f)
        val underRow = px[cx, (header.bottom + 3 * d).roundToInt()]
        assertTrue("the band: the sheet's ground just under the title row, not the card under it ($underRow, ground $ground)", dist(underRow) < 0.02f)
        // no hard line: half way down the fade the colour is between the ground and the card
        val mid = px[cx, (header.bottom + (SheetHeaderBand.BELOW + SheetHeaderBand.FADE / 2).value * d).roundToInt()]
        assertTrue("the band's lower edge fades (mid-fade $mid, ground $ground, card $card)", dist(mid) > 0.01f && dist(mid) < dist(card) - 0.01f)
        val abovePill = px[cx, (pill.top - (SheetHeaderBand.FADE / 2).value * d).roundToInt()]
        assertTrue("the list fades above the search pill, not cut at a line ($abovePill)", dist(abovePill) > 0.01f && dist(abovePill) < dist(card) - 0.01f)
        val behindPill = px[cx, (pill.top + 2 * d).roundToInt()]
        assertTrue("the pill's band is the sheet's ground ($behindPill)", dist(behindPill) < 0.02f)
    }
}
