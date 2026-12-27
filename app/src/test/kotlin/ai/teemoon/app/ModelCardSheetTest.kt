// The chat's model card at full height (the maintainer, Pixel 4d7bec30, 2026-12-09: "Corners and design"). ModelDetailScreen drew
// MaterialTheme's background — the BASE palette's, not the sheet's elevated one — so in dark the sheet's own 16dp top strip
// showed as a lighter band above a darker body, its lower edge a square second layer inside the rounded corners; the body
// drew no theme pattern, there was no grabber, the back pill sat 8dp from the curved edge and the name sat flush under it.
// iOS (the ios session's stills, the planning notes; ModelDetailView.swift:217-232): one ground
// with the tiled dots (.themePage) to the sheet's edge, the system grabber ~6pt under the top, the back control 16pt in from
// the sheet's side, the first card 45.7pt under the back disc (measured, SheetHeaderGapTest).
package ai.teemoon.app

import ai.teemoon.providers.KnownModel
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class ModelCardSheetTest {
    @get:Rule val rule = createComposeRule()

    /** Pond in dark, as on the maintainer's phone: a dotted theme, and dark is where the sheet's elevated ground differs from the base one. */
    private val theme = Themes.POND
    private val model = KnownModel("google/gemini-4-hydrogen", "Gemini 4 Hydrogen", "Google", "\$1.50/\$7.50", contextWindow = "1M")

    private fun showCard(theme: ThemeSpec = this.theme) {
        rule.setContent {
            TeemoonTheme(theme = theme, dark = true) {
                // the screen behind: plain red, so anything of it inside the sheet's shape (or the sheet outside it) shows
                Box(Modifier.fillMaxSize().background(Color.Red)) {
                    // every sheet is presented on the elevated palette, as MainActivity does
                    CompositionLocalProvider(LocalTeemoonPalette provides TeemoonColors.palette.elevated()) {
                        ModelCardSheet(visible = true, onDismiss = {}) {
                            ModelDetailScreen(model, confidentiality = "proxied", onCopyID = {}, onBack = {})
                        }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(2_000)
    }

    @Test fun theCardIsOneSurfaceClippedToTheSheetWithItsPatternAndGrabber() {
        showCard()
        val d = rule.density.density
        val sheet = rule.onNodeWithTag("sheet").fetchSemanticsNode().boundsInRoot
        val shot = rule.onRoot().captureToImage()
        // the evidence crop's still (the planning notes): written only when asked for
        System.getenv("MODEL_CARD_SHOT")?.let { path ->
            java.io.FileOutputStream(path).use { shot.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        val px = shot.toPixelMap()
        val left = sheet.left.roundToInt(); val top = sheet.top.roundToInt(); val right = sheet.right.roundToInt()

        // 1. the top corners: nothing of the sheet outside its rounded shape, nothing of the screen behind inside it
        val r = cornerRadius(px, left, top, right)
        assertTrue("the full-height sheet has rounded top corners (radius $r px)", r > 20 * d)
        // the corner is iOS's continuous one (ContinuousCornerShape): it crosses the diagonal where the circle of its radius
        // does but eases in from the sides, up to 0.0125 r inside that circle (SheetCornerProfileTest), so the band "inside"
        // starts that much further in
        val ease = 0.0125f * r
        var outside = 0; var inside = 0
        for (dy in 0 until r.toInt()) for (dx in 0 until r.toInt()) {
            val dist = hypot(r - dx - 0.5f, r - dy - 0.5f)
            for (x in listOf(left + dx, right - 1 - dx)) {
                val c = px[x, top + dy]
                if (dist > r + 2f && !reddish(c)) outside++
                if (dist < r - 2f - ease && reddish(c)) inside++
            }
        }
        assertEquals("no sheet pixel outside the rounded shape at the top corners", 0, outside)
        assertEquals("no screen-behind pixel inside the rounded shape at the top corners", 0, inside)

        // 2. one ground: the top strip (above the bar) and the body below the content are the same colour (each band's
        // commonest colour, which is the ground between the pattern's dots)
        val stripY = (top + 3 * d).roundToInt() until (top + 13 * d).roundToInt()
        val stripX = (left + 100 * d).roundToInt() until (right - 100 * d).roundToInt()
        val bodyY = (sheet.bottom - 200 * d).roundToInt() until (sheet.bottom - 80 * d).roundToInt()
        val bodyX = (left + 60 * d).roundToInt() until (right - 60 * d).roundToInt()
        val strip = ground(px, stripX, stripY); val body = ground(px, bodyX, bodyY)
        assertTrue("one ground across the top strip and the body (strip $strip, body $body)",
            abs(strip.red - body.red) + abs(strip.green - body.green) + abs(strip.blue - body.blue) < 0.01f)

        // 3. the theme's pattern on the card's ground, the strip included (iOS .themePage: dots to the sheet's edge)
        assertTrue("the theme's dots in the body (${inked(px, bodyX, bodyY, body)} px)", inked(px, bodyX, bodyY, body) > 50)
        assertTrue("the theme's dots in the top strip (${inked(px, stripX, stripY, strip)} px)", inked(px, stripX, stripY, strip) > 5)

        // 4. the grabber
        rule.onNodeWithTag("sheet.grabber", useUnmergedTree = true).assertExists("the model card shows the sheet's grabber, as iOS's")

        // 5. the header: the back disc concentric with the sheet's corner (2026-12-14: SheetButtons, the corner
        // less 22 from the side and the top; it was iOS's 16 from the side, frame 16,78); the name a Form inset under the bar
        val back = rule.onNodeWithContentDescription("back").fetchSemanticsNode().boundsInRoot   // the round chevron button
        val inset = SheetButtons.inset((r / d).dp).value
        assertEquals("the back disc's leading edge is the corner (${r / d} dp) less 22 in from the sheet's side", inset, (back.left - left) / d, 1.5f)
        assertEquals("and the same under the sheet's top", inset, (back.top - top) / d, 1.5f)
        val name = rule.onNodeWithText("gemini 4 hydrogen").fetchSemanticsNode().boundsInRoot
        assertTrue("a gap between the header and the model's name (${(name.top - back.bottom) / d} dp)", (name.top - back.bottom) / d >= 24f)
    }

    /**
     * The card's three remaining differences from iOS (the maintainer 2026-12-09 in review: "Yes match ios"; ModelDetailView.swift:65-74
     * (iOS v1.3.0) and the stills under the planning notes), in slow sloth dark, where the theme's
     * title colour is its accent and its dotted ground would show through a card that drew none:
     * 1. back is iOS's round chevron button — 44dp, no text, TalkBack "back" — not the "back" text pill;
     * 2. the "model" title is the text colour, not the theme's accent title;
     * 3. the name, the host and the id sit in ONE grey grouped card (iOS Form's first Section) with the copy icon at the
     *    id's trailing edge, its fill not the page's ground and no pattern inside it.
     */
    @Test fun theHeaderAndTheIdCardMatchIos() {
        showCard(Themes.SLOW_SLOTH)
        val d = rule.density.density
        val shot = rule.onRoot().captureToImage()
        // the evidence crop's still (the planning notes): written only when asked for
        System.getenv("MODEL_CARD_IOS_SHOT")?.let { path ->
            java.io.FileOutputStream(path).use { shot.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        val px = shot.toPixelMap()

        // 1. the round back button
        rule.onAllNodesWithText("back").assertCountEquals(0)
        val back = rule.onNodeWithContentDescription("back").fetchSemanticsNode().boundsInRoot
        assertEquals("the back button is 44dp wide", 44f, back.width / d, 1f)
        assertEquals("the back button is 44dp tall", 44f, back.height / d, 1f)

        // 2. the title in the text colour: label-coloured ink in its bounds, none of the theme's accent title
        val palette = Themes.SLOW_SLOTH.palette(dark = true).elevated()
        val title = rule.onNodeWithText("model").fetchSemanticsNode().boundsInRoot
        val tx = title.left.roundToInt() until title.right.roundToInt(); val ty = title.top.roundToInt() until title.bottom.roundToInt()
        assertTrue("the title's letters are the text colour (${near(px, tx, ty, palette.label)} px)", near(px, tx, ty, palette.label) > 20)
        assertEquals("no pixel of the title in the theme's accent title colour", 0, near(px, tx, ty, palette.title))

        // 3. one card around the name, the host and the id, with the copy icon in it
        val card = rule.onNodeWithTag("model.idCard").fetchSemanticsNode().boundsInRoot
        for (t in listOf("gemini 4 hydrogen", "google", "google/gemini-4-hydrogen")) {
            val b = rule.onNodeWithText(t).fetchSemanticsNode().boundsInRoot
            assertTrue("\"$t\" inside the card ($b in $card)", card.contains(b.topLeft) && card.contains(androidx.compose.ui.geometry.Offset(b.right - 1, b.bottom - 1)))
        }
        val copy = rule.onNodeWithContentDescription("copy").fetchSemanticsNode().boundsInRoot
        assertTrue("the copy icon at the card's trailing edge", card.contains(copy.center) && card.right - copy.right < 24 * d)
        val name = rule.onNodeWithText("gemini 4 hydrogen").fetchSemanticsNode().boundsInRoot
        // the band of the card above the name, clear of its corners and the theme's outline: its fill, and no dot of the
        // pattern in it (the tag's bounds take InsetGroup's 16dp side margins)
        val bandX = (card.left + 56 * d).roundToInt() until (card.right - 56 * d).roundToInt()
        val bandY = (card.top + 5 * d).roundToInt() until (name.top - 1).roundToInt()
        val fill = ground(px, bandX, bandY)
        val pageGround = ground(px, bandX, (card.top - 20 * d).roundToInt() until (card.top - 4 * d).roundToInt())
        assertTrue("the card's fill ($fill) is not the page's ground ($pageGround)",
            abs(fill.red - pageGround.red) + abs(fill.green - pageGround.green) + abs(fill.blue - pageGround.blue) > 0.03f)
        assertEquals("no pattern inside the card ($bandX × $bandY, fill $fill)", 0, inked(px, bandX, bandY, fill))
        // measured on the iOS still (c6cc0f7f model-card-top-edge-2x, 2.736 px/pt: back disc 213-334, card 459): 45.7 pt, not the
        // ~35 read by eye before (SheetHeaderGapTest, 2026-12-09)
        assertEquals("the card's top is iOS's Form inset under the back disc", SheetHeaderGapTest.MODEL, (card.top - back.bottom) / d, 1f)
    }

    private fun near(px: PixelMap, xs: IntRange, ys: IntRange, c: Color): Int {
        var n = 0
        for (y in ys) for (x in xs) { val p = px[x, y]; if (abs(p.red - c.red) + abs(p.green - c.green) + abs(p.blue - c.blue) < 0.06f) n++ }
        return n
    }

    /**
     * The top-left corner's radius, from the diagonal: the first sheet pixel along x = y from the sheet's corner is at
     * r(1 - 1/sqrt 2) for a circular corner of radius r.
     */
    private fun cornerRadius(px: PixelMap, left: Int, top: Int, right: Int): Float {
        var t = 0
        while (t < (right - left) / 4 && reddish(px[left + t, top + t])) t++
        return t / (1f - 1f / kotlin.math.sqrt(2f))
    }

    private fun reddish(c: Color) = c.red - c.green > 0.15f && c.red - c.blue > 0.15f

    private fun ground(px: PixelMap, xs: IntRange, ys: IntRange): Color {
        val counts = HashMap<Int, Int>()
        for (y in ys) for (x in xs) { val c = px[x, y]; val k = (c.red * 255).roundToInt() shl 16 or ((c.green * 255).roundToInt() shl 8) or (c.blue * 255).roundToInt(); counts[k] = (counts[k] ?: 0) + 1 }
        val k = counts.maxBy { it.value }.key
        return Color(red = (k shr 16 and 255) / 255f, green = (k shr 8 and 255) / 255f, blue = (k and 255) / 255f)
    }

    private fun inked(px: PixelMap, xs: IntRange, ys: IntRange, g: Color): Int {
        var n = 0
        for (y in ys) for (x in xs) { val c = px[x, y]; if (abs(c.red - g.red) + abs(c.green - g.green) + abs(c.blue - g.blue) > 0.02f) n++ }
        return n
    }
}
