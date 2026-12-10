// the iOS test this was ported from was removed before release (iOS); this test keeps the behaviour
//
// the maintainer 2026-10-28: 1.1.0 needs a light theme "as aesthetic as the dark mode". The brand orange on white is 2.6:1, so
// text takes a darker shade in light; these pin WCAG AA (4.5:1) for every text colour on the ground it sits on, in
// both appearances, and that the tint really changes with the appearance. Light is Lift (1.1.2): its pairs are held on the
// grey ground and the white surfaces both.
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteContrastTest {
    private fun contrast(a: Color, b: Color): Double {
        val (la, lb) = a.luminance().toDouble() to b.luminance().toDouble()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    @Test fun everyTextColourReadsAtAAOnWhiteInLightAndOnBlackInDark() {
        for ((name, pair) in Palette.textPairs) {
            assertTrue("$name light ${contrast(pair.light, Color.White)}", contrast(pair.light, Color.White) >= 4.5)
            assertTrue("$name dark ${contrast(pair.dark, Color.Black)}", contrast(pair.dark, Color.Black) >= 4.5)
        }
    }

    @Test fun theBrandOrangeFailsAsTextOnWhiteWhichIsWhyFillsAndTextAreSeparateTokens() {
        assertTrue(contrast(Palette.accentFill.light, Color.White) < 4.5)
    }

    @Test fun theOrangeTintResolvesToTheTextShadePerAppearance() {
        // The maintainer's "C" (pm 2026-11-29): the split accent — light text #B65200, light and dark fill the brand #FF7A1A
        assertEquals(0xFFB65200.toInt(), TeemoonPalette.light(AppTintColor.ORANGE).tint.toArgb())
        assertEquals(0xFFFF7A1A.toInt(), TeemoonPalette.dark(AppTintColor.ORANGE).tint.toArgb())
        assertEquals(0xFFFF7A1A.toInt(), TeemoonPalette.light(AppTintColor.ORANGE).tintFill.toArgb())
        assertEquals(0xFFFF7A1A.toInt(), TeemoonPalette.dark(AppTintColor.ORANGE).tintFill.toArgb())
        assertEquals(0xFFFF7A1A.toInt(), TeemoonPalette.light(AppTintColor.ORANGE).accentFill.toArgb())
    }

    /** Light follows the system (Lift, 1.1.2); dark keeps the values it shipped with through 1.1.1, but for the verified green: iOS's #5CC78C (pm 2026-11-29). */
    @Test fun lightFollowsTheSystemAndDarkIsUnchanged() {
        assertTrue(FOLLOWS_SYSTEM_APPEARANCE)
        val d = TeemoonPalette.dark(AppTintColor.ORANGE)
        assertEquals(listOf(0xFF5CC78C, 0xFFFF9F0A, 0xFFFF7A1A).map { it.toInt() }, listOf(d.green, d.orange, d.tint).map { it.toArgb() })
    }

    // ── Lift (1.1.2 light round 2b NOTES.md, "Contrast"; the table in round2b/tools/contrast_table.md) ──────────────
    // Every text pair the light screens draw, on the ground it sits on: the warm ground (#F5F4F2, 1.2.0; Lift's #F1F2F4 before) and the white
    // surfaces (cards, capsules, composer, the user bubble). WCAG 2.x: text 4.5:1, icons and controls 3:1; the idle
    // (disabled) send and the hairlines are exempt.

    private val lift = TeemoonPalette.light(AppTintColor.ORANGE)
    private val ls = LightStyle.LIFT

    private fun texts(): List<Triple<String, Color, Color>> = listOf(
        Triple("reply text on the ground", lift.label, lift.background),
        Triple("user bubble text", lift.label, ls.bubbleFill),
        Triple("secondary on the ground", lift.secondaryLabel, lift.background),
        Triple("secondary on a card", lift.secondaryLabel, lift.groupedCard),
        Triple("secondary on a capsule", lift.secondaryLabel, ls.surface),
        // the composer's placeholder is a hint at ~3:1, not text (theComposerPlaceholderIsAHint, ThemeContrastTest)
        Triple("accent text (re-verify) on the ground", lift.tint, lift.background),
        Triple("accent text on a card", lift.tint, lift.groupedCard),
        Triple("sealed green on the ground", lift.green, lift.background),
        Triple("sealed green on a card", lift.green, lift.groupedCard),
        Triple("warning on the ground", lift.orange, lift.background),
        Triple("warning on a card", lift.orange, lift.groupedCard),
        Triple("red on a card", lift.red, lift.groupedCard),
        Triple("blue on a card", lift.blue, lift.groupedCard),
        Triple("mono key (secondary) on the ground", lift.secondaryLabel, lift.groupedBackground),
    )

    private fun controls(): List<Triple<String, Color, Color>> = listOf(
        // the ready disc's own edge (#FF7A1A on white, 2.6:1) is the accepted trade-off of "C": a control reads by its glyph
        Triple("send arrow (black) on accent.fill #FF7A1A", TintFill.ink(lift), lift.tintFill),
        Triple("stop square on the stop disc", ls.stopGlyph, ls.stopFill),
        Triple("stop disc on the composer", ls.stopFill, ls.surface),
        Triple("chrome glyphs (ink) on a capsule", lift.label, ls.surface),
        Triple("chip glyph (ink) on the composer", lift.label, ls.surface),
    )

    @Test fun everyLiftTextPairReadsAtAA() {
        val failing = texts().filter { (_, fg, bg) -> contrast(fg, bg) < 4.5 }.map { (n, fg, bg) -> "$n ${"%.2f".format(contrast(fg, bg))}" }
        assertTrue("under 4.5:1 → $failing", failing.isEmpty())
    }

    @Test fun everyLiftControlReadsAtThreeToOne() {
        val failing = controls().filter { (_, fg, bg) -> contrast(fg, bg) < 3.0 }.map { (n, fg, bg) -> "$n ${"%.2f".format(contrast(fg, bg))}" }
        assertTrue("under 3:1 → $failing", failing.isEmpty())
    }

    /** The spec's table holds in code: the lowest pairs it names, to two decimals. */
    @Test fun theSpecsLowestPairsAreTheNumbersInTheTable() {
        fun r(fg: Color, bg: Color) = "%.2f".format(contrast(fg, bg))
        // 1.2.0's warm light (pm 2026-11-29); the tertiary is not a text tier (chevrons, disabled values): 3.71 on white
        assertEquals("16.71", r(lift.label, lift.background))
        assertEquals("5.48", r(lift.secondaryLabel, lift.background))
        assertEquals("3.71", r(lift.tertiaryLabel, ls.surface))
        assertEquals("4.55", r(lift.tint, lift.background))
        assertEquals("4.93", r(lift.green, lift.background))
        assertEquals("8.05", r(TintFill.ink(lift), lift.tintFill))
    }

    // ── 1.1.2 light polish (the maintainer 2026-11-28, "Park themes, fix light": dark stays exactly, light gets targeted fixes) ──
    // Original light's three contrast fixes, agreed with iOS (pm 2026-11-28).

    /**
     * The ready send was #E25B0B under a white arrow, 3.66:1, then the fixed text orange (5.18:1), then the tint; since the maintainer's
     * "C" (pm 2026-11-29) it is accent.fill under its ink: black on light orange's #FF7A1A at 8.05, and every light tint's
     * fill under its ink at AA.
     */
    @Test fun theReadySendIsAccentFillUnderItsInkAtAAForEveryLightTint() {
        assertEquals(Color.Black, TintFill.ink(lift))
        assertEquals("8.05", "%.2f".format(contrast(Color.Black, Color(0xFFFF7A1A))))
        val failing = AppTintColor.entries.map { t -> val p = TeemoonPalette.light(t); t to contrast(TintFill.ink(p), p.tintFill) }.filter { it.second < 4.5 }
        assertTrue("under 4.5:1 → $failing", failing.isEmpty())
    }

    /** accent.text (light orange #B65200, the other tints' text tones) on every light ground at 4.5:1; on the fills, accent-on-fill. */
    @Test fun accentTextReadsAtAAOnEveryLightGroundAndFill() {
        val failing = AppTintColor.entries.flatMap { t -> val p = TeemoonPalette.light(t)
            listOf("$t on the ground" to contrast(p.tint, p.background), "$t on white" to contrast(p.tint, p.groupedCard),
                "$t on-fill on #ECEAE6" to contrast(p.tintOnFill, p.secondaryBackground), "$t on-fill on #EEECE8" to contrast(p.tintOnFill, p.fill)) }
            .filter { it.second < 4.5 }.map { (n, r) -> "$n ${"%.2f".format(r)}" }
        assertTrue("under 4.5:1 → $failing", failing.isEmpty())
    }

    /** The idle send was a flat #E6E8EC: now the ink at 8% over the composer, and its arrow still reads at 3:1 on it. */
    @Test fun theIdleSendIsTheInkAtEightPercentAndItsArrowReadsAtThreeToOne() {
        assertEquals(Color(0xFF17140F).copy(alpha = 0.08f).toArgb(), ls.sendIdle.toArgb())
        val disc = ls.sendIdle.compositeOver(ls.surface)
        assertTrue("idle arrow ${"%.2f".format(contrast(ls.sendIdleGlyph, disc))}", contrast(ls.sendIdleGlyph, disc) >= 3.0)
    }

    /**
     * The composer's placeholder: once the tertiary ink (#6F7682), then the secondary #68625A at 6.03:1, which competed with
     * typed text; now a hint (the maintainer 2026-11-30): ink2's hue dimmed to #989189, 3.11:1 on the white composer, under ink2.
     */
    @Test fun theComposerPlaceholderIsAHint() {
        assertEquals(0xFF989189.toInt(), ls.composerPlaceholder.toArgb())
        assertEquals(lift.placeholder, ls.composerPlaceholder)
        val onComposer = contrast(ls.composerPlaceholder, ls.surface)
        assertTrue("placeholder ${"%.2f".format(onComposer)}", onComposer in 3.0..3.3)
        assertTrue("dimmer than the secondary ink", onComposer < contrast(lift.secondaryLabel, ls.surface))
    }

    // Every tint in settings, checked against light: as text on the ground and on white, and white on it where it fills a
    // button. A tint that failed takes a light-only text shade, the same hue darkened in OKLCH (as ORANGE's accentText).

    /**
     * Every tint as text (links, text actions, action-row titles) on every ground and card it is drawn on, both modes, at
     * 4.5:1 (1.2.0, pm 2026-11-29): light's ground and white; dark's black ground, its #1C1C1E panel and sheet ground, and the
     * sheet card #2C2C2E (dark indigo was 2.75 there).
     */
    @Test fun everyTintReadsAtAAAsTextOnEveryGroundAndCardInBothModes() {
        val grounds = listOf("light ground" to (false to lift.background), "light card" to (false to lift.groupedCard),
            "dark ground" to (true to Color(0xFF000000)), "dark panel" to (true to Color(0xFF1C1C1E)), "dark sheet card" to (true to Color(0xFF2C2C2E)))
        val failing = AppTintColor.entries.flatMap { t -> grounds.map { (n, g) -> "$t on $n" to contrast(TeemoonPalette.tintColor(t, g.first), g.second) } }
            .filter { it.second < 4.5 }.map { (n, r) -> "$n ${"%.2f".format(r)}" }
        assertTrue("under 4.5:1 → $failing", failing.isEmpty())
    }

    /**
     * Placeholders and every other text take the secondary ink, never the tertiary (1.2.0, pm 2026-11-29): the tertiary is a
     * glyph tier (chevrons, disabled icons) at 3:1. Both inks on every ground a field or a caption sits on, both modes.
     */
    @Test fun theSecondaryInkReadsAtAAAndTheTertiaryAtThreeToOneOnEveryGround() {
        val dark = TeemoonPalette.dark(AppTintColor.ORANGE)
        val grounds = listOf(lift to listOf(lift.background, lift.groupedCard, lift.secondaryBackground),
            dark to listOf(Color(0xFF000000), Color(0xFF1C1C1E), Color(0xFF2C2C2E)))
        val failing = grounds.flatMap { (p, gs) -> gs.flatMap { g -> listOf(
            Triple("secondary on ${Integer.toHexString(g.toArgb())}", contrast(p.secondaryLabel, g), 4.5),
            Triple("tertiary glyph on ${Integer.toHexString(g.toArgb())}", contrast(p.tertiaryLabel, g), 3.0)) } }
            .filter { it.second < it.third }.map { "${it.first} ${"%.2f".format(it.second)}" }
        assertTrue("under the floor → $failing", failing.isEmpty())
    }

    /** The sources chip is the quiet chip (1.2.0, pm 2026-11-29): its words at AA and its globe at 3:1 on its fill, over the chat's ground, both modes. */
    @Test fun theSourcesChipIsQuietAndReads() {
        for (p in listOf(lift, TeemoonPalette.dark(AppTintColor.ORANGE))) {
            val fill = SourcesChipColours.fill(p).compositeOver(p.background)
            assertTrue("sources text ${contrast(SourcesChipColours.text(p), fill)}", contrast(SourcesChipColours.text(p), fill) >= 4.5)
            assertTrue("sources globe ${contrast(SourcesChipColours.glyph(p), fill)}", contrast(SourcesChipColours.glyph(p), fill) >= 3.0)
            assertTrue("never the tint or a blue", SourcesChipColours.fill(p) != p.tint && SourcesChipColours.fill(p) != p.blue)
        }
    }

    /** The accent-on-fill tone: every tint as text on light's fills (#ECEAE6, #EEECE8) at 4.5:1, and the same hue's tint in dark (1.2.0). */
    @Test fun theAccentOnFillToneReadsAtAAOnTheLightFills() {
        val failing = AppTintColor.entries.flatMap { t -> val p = TeemoonPalette.light(t)
            listOf("$t on #ECEAE6" to contrast(p.tintOnFill, p.secondaryBackground), "$t on #EEECE8" to contrast(p.tintOnFill, p.fill)) }
            .filter { it.second < 4.5 }.map { (n, r) -> "$n ${"%.2f".format(r)}" }
        assertTrue("under 4.5:1 → $failing", failing.isEmpty())
        for (t in AppTintColor.entries) assertEquals("$t dark", TeemoonPalette.dark(t).tint, TeemoonPalette.dark(t).tintOnFill)
    }

    @Test fun everyTintReadsAtAAInLight() {
        val failing = AppTintColor.entries.flatMap { t ->
            val c = TeemoonPalette.light(t).tint
            listOf("$t on the ground" to contrast(c, lift.background), "$t on white" to contrast(c, Color.White), "white on $t" to contrast(Color.White, c))
        }.filter { it.second < 4.5 }.map { (n, r) -> "$n ${"%.2f".format(r)}" }
        assertTrue("under 4.5:1 → $failing", failing.isEmpty())
    }

    /** The light shades, pinned: a change to one shows here by name, with its hue's old value in the commit's table. */
    @Test fun theLightTextShadesAreTheTablesValues() {
        // The maintainer's "C" (pm 2026-11-29): each at its dark tint's exact OKLCH hue
        val expected = mapOf(AppTintColor.BLUE to 0xFF066CD2, AppTintColor.GREEN to 0xFF037F2C, AppTintColor.RED to 0xFFD9191A, AppTintColor.PINK to 0xFFD5214A,
            AppTintColor.PURPLE to 0xFF9C46C7, AppTintColor.TEAL to 0xFF026776, AppTintColor.MINT to 0xFF017A78, AppTintColor.YELLOW to 0xFF836D06,
            AppTintColor.BROWN to 0xFF8A683C, AppTintColor.GRAY to 0xFF6D6D74, AppTintColor.INDIGO to 0xFF5856D6, AppTintColor.ORANGE to 0xFFB65200,
            AppTintColor.MONOCHROME to 0xFF000000)
        assertEquals(AppTintColor.entries.toSet(), expected.keys)
        for ((t, v) in expected) assertEquals("$t light", v.toInt(), TeemoonPalette.tintColor(t, dark = false).toArgb())
    }

    /** A coherent set: no two light tints near-twins (CIEDE2000 under 10 reads as the same colour beside each other). */
    @Test fun noTwoLightTintsAreNearTwins() {
        val tints = AppTintColor.entries.map { it to TeemoonPalette.tintColor(it, dark = false) }
        val close = tints.flatMapIndexed { i, (a, ca) -> tints.drop(i + 1).map { (b, cb) -> "$a/$b" to deltaE00(ca, cb) } }.filter { it.second < 10.0 }
        assertTrue("ΔE00 under 10 → ${close.map { (n, d) -> "$n ${"%.1f".format(d)}" }}", close.isEmpty())
    }

    /** CIE L*a*b* (D65) of an sRGB colour. */
    private fun lab(c: Color): DoubleArray {
        fun lin(v: Float) = v.toDouble().let { if (it <= 0.04045) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
        val (r, g, b) = Triple(lin(c.red), lin(c.green), lin(c.blue))
        val x = (0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047; val y = 0.2126 * r + 0.7152 * g + 0.0722 * b; val z = (0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883
        fun f(t: Double) = if (t > 0.008856) Math.cbrt(t) else 7.787 * t + 16.0 / 116
        return doubleArrayOf(116 * f(y) - 16, 500 * (f(x) - f(y)), 200 * (f(y) - f(z)))
    }

    /** CIEDE2000 (Sharma, Wu, Dalal 2005). */
    private fun deltaE00(c1: Color, c2: Color): Double {
        val (l1, a1, b1) = lab(c1).toList(); val (l2, a2, b2) = lab(c2).toList()
        val cb = (Math.hypot(a1, b1) + Math.hypot(a2, b2)) / 2
        val g = 0.5 * (1 - Math.sqrt(Math.pow(cb, 7.0) / (Math.pow(cb, 7.0) + Math.pow(25.0, 7.0))))
        val a1p = (1 + g) * a1; val a2p = (1 + g) * a2
        val c1p = Math.hypot(a1p, b1); val c2p = Math.hypot(a2p, b2)
        fun hue(b: Double, a: Double) = (Math.toDegrees(Math.atan2(b, a)) + 360) % 360
        val h1p = hue(b1, a1p); val h2p = hue(b2, a2p)
        val dL = l2 - l1; val dC = c2p - c1p
        val dh = when { c1p * c2p == 0.0 -> 0.0; h2p - h1p > 180 -> h2p - h1p - 360; h2p - h1p < -180 -> h2p - h1p + 360; else -> h2p - h1p }
        val dH = 2 * Math.sqrt(c1p * c2p) * Math.sin(Math.toRadians(dh / 2))
        val lb = (l1 + l2) / 2; val cbp = (c1p + c2p) / 2
        val hb = when { c1p * c2p == 0.0 -> h1p + h2p; Math.abs(h1p - h2p) <= 180 -> (h1p + h2p) / 2; h1p + h2p < 360 -> (h1p + h2p + 360) / 2; else -> (h1p + h2p - 360) / 2 }
        val t = 1 - 0.17 * Math.cos(Math.toRadians(hb - 30)) + 0.24 * Math.cos(Math.toRadians(2 * hb)) + 0.32 * Math.cos(Math.toRadians(3 * hb + 6)) - 0.20 * Math.cos(Math.toRadians(4 * hb - 63))
        val dTheta = 30 * Math.exp(-Math.pow((hb - 275) / 25, 2.0)); val rc = 2 * Math.sqrt(Math.pow(cbp, 7.0) / (Math.pow(cbp, 7.0) + Math.pow(25.0, 7.0)))
        val sl = 1 + 0.015 * Math.pow(lb - 50, 2.0) / Math.sqrt(20 + Math.pow(lb - 50, 2.0)); val sc = 1 + 0.045 * cbp; val sh = 1 + 0.015 * cbp * t
        val rt = -Math.sin(Math.toRadians(2 * dTheta)) * rc
        return Math.sqrt(Math.pow(dL / sl, 2.0) + Math.pow(dC / sc, 2.0) + Math.pow(dH / sh, 2.0) + rt * (dC / sc) * (dH / sh))
    }

    /** Dark tints: 1.1.1's, six lifted in OKLCH lightness to AA on the sheet card (1.2.0, pm 2026-11-29). */
    @Test fun darkTintsAreTheTablesValues() {
        val expected = mapOf(AppTintColor.ORANGE to 0xFFFF7A1A, AppTintColor.BLUE to 0xFF3B93FE, AppTintColor.GREEN to 0xFF30D158, AppTintColor.RED to 0xFFFF5A4D,
            AppTintColor.PINK to 0xFFFF566E, AppTintColor.PURPLE to 0xFFCA65FE, AppTintColor.INDIGO to 0xFF8087FE, AppTintColor.TEAL to 0xFF40C8E0,
            AppTintColor.MINT to 0xFF63E6E2, AppTintColor.YELLOW to 0xFFFFD60A, AppTintColor.BROWN to 0xFFAC8E68, AppTintColor.GRAY to 0xFF939398,
            AppTintColor.MONOCHROME to 0xFFFFFFFF)
        assertEquals(AppTintColor.entries.toSet(), expected.keys)
        for ((t, v) in expected) assertEquals("$t dark", v.toInt(), TeemoonPalette.tintColor(t, dark = true).toArgb())
    }

    /**
     * The alert in light (design review of 1.1.2 light: the dark card stayed in light, its orange and red buttons near
     * 2.2:1). Every colour [IosAlert] draws comes from [AlertColors], so a hard-coded colour cannot escape this test.
     */
    @Test fun theLightAlertReadsAtAA() {
        val a = AlertColors.of(lift, ls)
        val pairs = listOf("title on the card" to (a.title to a.card), "message on the card" to (a.message.compositeOver(a.card) to a.card),
            "action on its button" to (a.accent to a.button), "destructive action on its button" to (a.destructive to a.button))
        val failing = pairs.filter { (_, p) -> contrast(p.first, p.second) < 4.5 }
            .map { (n, p) -> "$n ${"%.2f".format(contrast(p.first, p.second))}" }
        assertTrue("under AA → $failing", failing.isEmpty())
        assertTrue("the light alert is a light card", a.card.luminance() > 0.9f)
        assertTrue("its buttons are a step off the card", a.button != a.card && a.edge != null)
    }
}
