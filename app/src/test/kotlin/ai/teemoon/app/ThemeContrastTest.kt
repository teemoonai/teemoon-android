// Every theme × mode × pair, generated from Themes.defined (themes-1.1.md guardrail 8: "every text pair ≥4.5:1 per theme
// (generated test)"). Text 4.5:1: ink, ink2, the accent text and the link on the grounds they sit on; the accent as text on
// the fills (accentOnFill); the ink on the accent fill; the display title on its ground (and on white, the sticker's
// stroke); the trust hues on the ground and the cards. Glyphs 3:1: ink3 and a raised disc's edge. A translucent rung is
// measured composited over the ground under it. A new theme is held by adding it to Themes (the later ones with -Pteemoon.laterThemes=true).
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeContrastTest {
    private data class Pair(val what: String, val fg: Color, val bg: Color, val floor: Double)

    private fun pairs(t: ThemeSpec, dark: Boolean): List<Pair> {
        val c = t.colors(dark)
        fun solid(x: Color, under: Color = c.ground) = if (x.alpha < 1f) x.compositeOver(under) else x
        val fill = solid(c.fill, c.panel)
        // where text sits: the grounds and cards of the chat and the grouped pages, and in dark the sheets
        val grounds = buildList {
            add("ground" to c.ground); add("card" to c.card); add("panel" to c.panel); add("raised" to c.raised); add("bubble" to c.bubble)
            if (dark) { add("sheetGround" to c.sheetGround); add("sheetCard" to c.sheetCard) }
        }
        val accentGrounds = grounds.filter { it.first in setOf("ground", "card", "raised", "sheetGround") || (dark && it.first == "sheetCard") }
        val out = mutableListOf<Pair>()
        for ((n, bg) in grounds) { out += Pair("ink on $n", c.ink, bg, 4.5); out += Pair("ink2 on $n", c.ink2, bg, 4.5); out += Pair("ink3 on $n", c.ink3, bg, 3.0) }
        for ((n, bg) in accentGrounds) { out += Pair("accentText on $n", c.accentText, bg, 4.5); out += Pair("link on $n", c.link, bg, 4.5) }
        // the accent as text on a fill: light's fill rungs (the bubble's warm tone, the fill); dark's are the panel and the
        // sheet card (TeemoonPalette.tintOnFillColor), its translucent fill carries glyphs, not accent text
        if (dark) { out += Pair("accentOnFill on panel", c.accentOnFill, c.panel, 4.5); out += Pair("accentOnFill on sheetCard", c.accentOnFill, c.sheetCard, 4.5) }
        else { out += Pair("accentOnFill on bubble", c.accentOnFill, c.bubble, 4.5); out += Pair("accentOnFill on fill", c.accentOnFill, fill, 4.5) }
        out += Pair("ink on fill", c.ink, fill, 4.5)
        out += Pair("onAccent on accentFill", c.onAccent, c.accentFill, 4.5)
        out += Pair("title on ground", c.title, c.ground, 4.5); out += Pair("title on card", c.title, c.card, 4.5)
        if (dark) out += Pair("title on sheetGround", c.title, c.sheetGround, 4.5)
        if (t.title == TitleStyle.STICKER && !dark) out += Pair("title on its white stroke", c.title, Color.White, 4.5)
        // word-art: every colour of the title's cycle, on every ground a title sits on
        for ((i, w) in c.titleCycle.withIndex()) {
            out += Pair("title cycle $i on ground", w, c.ground, 4.5); out += Pair("title cycle $i on card", w, c.card, 4.5)
            if (dark) out += Pair("title cycle $i on sheetGround", w, c.sheetGround, 4.5)
        }
        for ((n, hue) in listOf("ok" to c.ok, "warning" to c.warning, "danger" to c.danger)) {
            out += Pair("$n on ground", hue, c.ground, 4.5); out += Pair("$n on card", hue, c.card, 4.5)
            if (dark) out += Pair("$n on sheetCard", hue, c.sheetCard, 4.5)
            // a dark alert's button sits on the sheet ground (AlertColors): its destructive label is the danger there
            if (dark) out += Pair("$n on sheetGround", hue, c.sheetGround, 4.5)
        }
        out += Pair("raisedEdge on ground", c.raisedEdge, c.ground, 3.0)
        // the composer's placeholder: a hint at 3:1 (not text's 4.5) over the fill the composer actually draws
        // (ComposerSurface: a poster block holds the light set on its white field in both modes), the inks it actually
        // draws there. The composer is opaque: the theme's pattern never draws under it (pm 2026-11-30)
        val composer = ComposerSurface.fill(t, dark)
        out += Pair("placeholder on the composer", ComposerSurface.colors(t, dark).placeholder, composer, 3.0)
        // the theme's background drawn over the ground, under the chat's text (ThemeDecor.drawPattern: the coconut can's palm
        // fronds behind a reply, the dots): every text role on the ground, measured over the
        // pattern composited at full strength (where a frond or a ring is, not between them)
        // the background axis's two layers, each measured on its own: the tiled pattern, and the big art element
        val layers = listOfNotNull(t.background.pattern?.let { Triple(it.colour(dark), true, false) }, t.background.art?.let { Triple(it.colour(dark), false, it.place != null) })
        for ((layer, tiled, placed) in layers) {
            val over = layer.compositeOver(c.ground)
            // the title over the pattern (kit 0.1.5 rules.contrast): in dark for every theme with a background — dark's sticker
            // edge is a thin line in the ground (StickerEdge), so the fill reads on the pattern itself; in light only a plain
            // or word-art title, a light sticker sitting on its own white edge (title on white above). Word-art's own colours
            // only over a tiled pattern: a placed element (the palm) stays below the title band
            // (ThemeEngineTest.theCoconutPalmIsPlacedAsTheMockDrawsIt), so there the kit's one pair, the title role, is measured.
            val titles = if (!dark && t.title == TitleStyle.STICKER) emptyList()
                else listOf("title" to c.title) + (if (placed) emptyList() else c.titleCycle.mapIndexed { i, w -> "title cycle $i" to w })
            val text = listOf("ink" to c.ink, "ink2" to c.ink2, "accentText" to c.accentText, "link" to c.link,
                "ok" to c.ok, "warning" to c.warning, "danger" to c.danger) + titles
            for ((n, fg) in text) out += Pair("$n over the pattern", fg, over, 4.5)
            out += Pair("ink3 over the pattern", c.ink3, over, 3.0)
            // every view is themed (pm 2026-11-30): a dark sheet (the chats list, settings, where) draws its tiled pattern over
            // the sheet's own ground, under its section labels and footers
            if (dark && tiled) {
                val sheetOver = layer.compositeOver(c.sheetGround)
                // text only: ink3 (chevrons, disabled glyphs) sits inside a sheet's cards, not on its ground (cloud sheep's dots would
                // take it to 2.89:1 there; listed for the kit)
                out += Pair("ink over the pattern on sheetGround", c.ink, sheetOver, 4.5); out += Pair("ink2 over the pattern on sheetGround", c.ink2, sheetOver, 4.5)
            }
        }
        if (dark) {
            out += Pair("ink on platter", c.ink, c.platter, 4.5)
            out += Pair("alertMessage on sheetCard", solid(c.alertMessage, c.sheetCard), c.sheetCard, 4.5)
            // the stop button while a reply streams (DesignKit: the theme's fill on the composer panel, the ink square):
            // the disc must still read as a button on the panel (the kit's "disc" floor, 1.3), its square a glyph
            out += Pair("stop disc on the panel", fill, c.panel, 1.3)
            out += Pair("stop glyph on its disc", c.ink, fill, 3.0)
        } else {
            val ls = t.lightStyle
            out += Pair("idle send glyph on its disc", ls.sendIdleGlyph, ls.sendIdle.compositeOver(ls.surface), 3.0)
            out += Pair("stop glyph on its disc", ls.stopGlyph, ls.stopFill, 3.0)
        }
        return out
    }

    /**
     * What the default shipped below a floor before themes existed; the default draws today's look unchanged, so these
     * are listed rather than moved. 1.2.0's dark trust red on the sheet card (#FF453A on #2C2C2E, 4.09:1).
     */
    private val defaultsKnown = setOf("teemoon dark: danger on sheetCard")

    @Test fun everyThemeModeAndPairMeetsItsFloor() {
        val failures = mutableListOf<String>()
        var checked = 0
        for (t in Themes.defined) for (dark in listOf(false, true)) for (p in pairs(t, dark)) {
            checked++
            val key = "${t.name} ${if (dark) "dark" else "light"}: ${p.what}"
            val r = contrastRatio(p.fg, p.bg)
            if (r < p.floor && key !in defaultsKnown) failures += "$key %.2f < %.1f".format(r, p.floor)
        }
        assertTrue("checked $checked pairs; under the floor:\n" + failures.joinToString("\n"), failures.isEmpty())
        assertTrue("the generator covers every theme ($checked pairs)", checked >= Themes.defined.size * 80)
    }

    /**
     * A sheet's close and back controls, non-text (WCAG 1.4.11, 3:1), every theme × mode, from the values the controls paint
     * ([SheetControlSurface]; iOS: pond dark at AX3 read 1.65:1 beside the close glyph, pm 2026-12-02): the glyph on its disc,
     * and the disc on the sheet's ground — or, a near-ground disc (every theme's, by design), the glyph on the ground. The circle and
     * the pill alike (a flat shape draws the circle's glyph bare). The control is 44dp with a 22dp glyph at every font scale,
     * so 1.0 and 2.0 are one set of tokens here; the sweep reads both on the pixels.
     */
    @Test fun everySheetCloseAndBackControlReads() {
        val out = mutableListOf<String>()
        var checked = 0
        for (t in Themes.defined) for (dark in listOf(false, true)) for (pill in listOf(false, true)) {
            val where = "${t.name} ${if (dark) "dark" else "light"} ${if (pill) "pill" else "circle"}"
            val g = SheetControlSurface.glyph(t, dark); val ground = SheetControlSurface.ground(t, dark); val fill = SheetControlSurface.fill(t, dark, pill)
            checked++
            SheetControlSurface.problem(g, fill, ground)?.let { out += "$where: $it" }
        }
        assertTrue(out.joinToString("\n"), out.isEmpty())
        assertTrue("every theme, both modes, both controls ($checked)", checked == Themes.defined.size * 4)
    }

    /** The check has teeth: a faint glyph, a visible disc under 3:1 (iOS's 1.65), and a bare glyph under 3:1 each fail. */
    @Test fun theSheetControlCheckCatchesEachFailure() {
        val ground = Color(0xFF1B2E23)
        assertTrue(SheetControlSurface.problem(Color(0xFF3A5A47), Color(0xFF24402F), ground) != null)   // glyph 1.48 on the disc
        assertTrue(SheetControlSurface.problem(Color.White, Color(0xFF4A6E58), ground) != null)          // a disc 2.51 on the ground
        assertTrue(SheetControlSurface.problem(Color(0xFF3A5A47), null, ground) != null)                 // a bare glyph 1.87
        assertTrue(SheetControlSurface.problem(Color.White, Color(0xFF24402F), ground) == null)          // pond dark as shipped
    }

    /**
     * A capsule tag's text on its own fill (the Pixel smoke tour, 2026-12-02: "may have been exposed" read 4.14:1 in nap cat
     * dark, #FF9F0A on its 15% tint over the sheet's card; after 19d18077, 4.49:1 in mochi dark, #FFA737 on #654337, where the
     * tokens said 4.53 on #654238 — the device's blend lands a unit off). Every tone a CapsuleTag takes — ok (the "primary · own
     * quote" tag), warning (the exposure badge, a tag-pinned image), danger (an unverified image) — in every theme and mode: its
     * ink ([CapsuleInk.ink] over [CapsuleInk.cards], what CapsuleTag draws) on the fill COMPOSITED over every surface a capsule is
     * drawn on. Those are the grouped card in both palettes (a chats-list row: ThreadsScreen's row background; a trust evidence
     * card: EnclaveGroupView), so the theme's card and, in dark, its sheet card (the chats list and the trust ladder are sheets).
     * Filter B's menu (ChatFilterMenuRows on secondaryBackground) and its search-field token (ChatFilterToken) draw no capsule: a
     * row's capsule is hidden while the exposure filter is on. Floors: 4.6:1 as solved, and 4.5:1 with the fill a unit off on
     * every channel toward the ink (the device's blend). One ink per tone, theme and mode: the worst of the surfaces.
     */
    @Test fun everyCapsuleInkReadsOnItsCompositedFill() {
        val out = mutableListOf<String>()
        var checked = 0
        for (t in Themes.defined) for (dark in listOf(false, true)) {
            val p = t.palette(dark)
            val surfaces = (listOf("card" to t.colors(dark).card, "grouped card" to p.groupedCard, "sheet card" to p.elevated().groupedCard)
                + CapsuleInk.cards(t, dark).map { "capsule card" to it }).distinctBy { it.second }
            for ((n, tone) in listOf("ok" to p.green, "warning" to p.orange, "danger" to p.red)) {
                val ink = CapsuleInk.ink(tone, CapsuleInk.cards(t, dark))
                for ((where, card) in surfaces) {
                    checked++
                    val fill = CapsuleInk.fill(tone, card)
                    val r = contrastRatio(ink, fill)
                    val key = "${t.name} ${if (dark) "dark" else "light"} $n on the $where"
                    if (r < 4.6) out += "$key: %.2f < 4.6 (%s on %s)".format(r, hex(ink), hex(fill))
                    // the device's blend: the fill a unit off on each channel, toward the ink
                    val step = if (ink.luminance() > fill.luminance()) 1 else -1
                    val a = fill.toArgb()
                    val off = Color((((a shr 16) and 0xFF) + step).coerceIn(0, 255), (((a shr 8) and 0xFF) + step).coerceIn(0, 255), ((a and 0xFF) + step).coerceIn(0, 255))
                    val ro = contrastRatio(ink, off)
                    if (ro < CapsuleInk.FLOOR) out += "$key: %.2f < 4.5 with the fill a unit off (%s on %s)".format(ro, hex(ink), hex(off))
                    // lightness only: the tone itself where it reads, else the same OKLCH hue (8-bit rounding: within 2°)
                    val dh = kotlin.math.abs(Oklch.of(ink).h - Oklch.of(tone).h).let { if (it > 180) 360 - it else it }
                    if (dh > 2.0) out += "$key: the ink's hue moved %.2f°".format(dh)
                    System.getenv("TEEMOON_CAPSULE_TABLE")?.let { println("\nCAPSULE\t$key\t${hex(tone)}\t%.2f\t${hex(ink)}\t%.2f\t${hex(fill)}".format(contrastRatio(tone, fill), r)) }
                }
            }
        }
        assertTrue("checked $checked capsules:\n" + out.joinToString("\n"), out.isEmpty())
        assertTrue("every theme, both modes, three tones ($checked)", checked >= Themes.defined.size * 2 * 3)
    }

    private fun hex(c: Color) = "#%06X".format(c.toArgb() and 0xFFFFFF)

    /** The listed default gaps are real (so the list cannot outlive a fix silently). */
    @Test fun theDefaultsKnownGapsAreStillThere() {
        val c = Themes.TEEMOON.colors(dark = true)
        assertTrue(contrastRatio(c.danger, c.sheetCard) < 4.5)
    }

    /** The trust hues never move hue in a theme: a re-solved one keeps its OKLCH hue within 0.5°. */
    @Test fun trustHuesKeepTheirHueInEveryTheme() {
        for (dark in listOf(false, true)) {
            val base = Themes.TEEMOON.colors(dark)
            for (t in Themes.defined) {
                val c = t.colors(dark)
                for ((n, a, b) in listOf(Triple("ok", base.ok, c.ok), Triple("warning", base.warning, c.warning), Triple("danger", base.danger, c.danger))) {
                    val d = kotlin.math.abs(Oklch.of(a).h - Oklch.of(b).h)
                    assertTrue("${t.name} $n hue moved ${"%.2f".format(d)}°", d < 0.5)
                }
            }
        }
    }

    /**
     * The composer's inks against the fill ACTUALLY drawn under them (pm 2026-12-01: the coconut can's dark composer is the
     * can's white block, and a check measured the dark set's ink2 there at 2.07:1). For every theme and mode, from the engine
     * ([ComposerSurface], which the poster block's theme reads too): the placeholder a hint (3.0-3.3, dimmer than ink2), ink2
     * as text (4.5), and the chips' text, ink and ink2, on the chips' fill (4.5). The fill a poster block draws is its light
     * set's surface; any other composer's is the mode's (light: the light style's surface; dark: the panel).
     */
    @Test fun theComposerInksReadOnTheFillActuallyDrawn() {
        val out = mutableListOf<String>()
        for (t in Themes.defined) for (dark in listOf(false, true)) {
            val where = "${t.name} ${if (dark) "dark" else "light"}"
            val c = ComposerSurface.colors(t, dark); val fill = ComposerSurface.fill(t, dark); val chip = ComposerSurface.chipFill(t, dark)
            // the fill as drawn: a poster block's field is its light set's surface in both modes
            val drawn = if (t.layout == ThemeLayout.POSTER || !dark) t.lightStyle.surface else t.colors(true).panel
            if (fill != drawn) out += "$where: ComposerSurface's fill ${fill} is not the drawn ${drawn}"
            val p = contrastRatio(c.placeholder, drawn); val i2 = contrastRatio(c.ink2, drawn)
            if (p < 3.0) out += "$where: placeholder %.2f under 3.0 on the drawn fill".format(p)
            if (p > 3.3) out += "$where: placeholder %.2f over 3.3 on the drawn fill".format(p)
            if (p >= i2) out += "$where: placeholder %.2f is not dimmer than the composer's ink2 %.2f".format(p, i2)
            if (i2 < 4.5) out += "$where: the composer's ink2 reads %.2f on the drawn fill".format(i2)
            for ((n, ink) in listOf("ink" to c.ink, "ink2" to c.ink2)) {
                val r = contrastRatio(ink, chip)
                if (r < 4.5) out += "$where: chip text $n reads %.2f on the chip".format(r)
            }
        }
        assertTrue(out.joinToString("\n"), out.isEmpty())
    }
}
