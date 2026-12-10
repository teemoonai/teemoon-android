// The jump characters (1.2.0; JumpCharacter.kt) as data and pure motion: every theme has one, a mascot theme's is its
// mascot, every reaction starts and ends at rest within 600 ms, nothing moves under Reduce Motion, and the switch saves
// through the appearance page's own setter. The screen is JumpCharacterTest's; the long press's row is ThemeRowTest's.
package ai.teemoon.app

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class JumpCharacterLogicTest {
    /**
     * Port of iOS JumpCharacterLogicTests.everyThemeListOffersOnlyTheShownThemes (3b44f8a6; iOS Debug listed all 15). Every
     * list the user can reach offers the shown seven, in every build (-Pteemoon.laterThemes=true compiles all 15): the
     * Appearance grid's default, the long-press row and TalkBack's next / previous theme all read Themes.all, and
     * stepping either way round visits exactly those seven. No main source outside the theme tables reads Themes.defined
     * or ThemeId.entries (the lists that include the hidden ones). Not red on Android: a guard, kept with iOS's.
     */
    @Test fun everyThemeListOffersOnlyTheShownThemes() {
        // cloud sheep kept for later (the maintainer 2026-12-03, pm: "with the body its the odd man out"): seven shown
        val shown = listOf("teemoon", "mochi", "napCat", "pond", "slowSloth", "axolotl", "shiba")
        assertEquals(shown, Themes.all.map { it.id.stored })
        assertTrue(Themes.all.none { it.hidden })
        for (by in listOf(1, -1)) {
            var saved = ThemeId.TEEMOON
            val switcher = ThemeSwitcher({ saved }, { saved = it })
            val visited = List(shown.size) { switcher.step(by).stored }
            assertEquals("step($by) visits the shown seven once each", shown.toSet(), visited.toSet())
            assertEquals("step($by) wraps back to teemoon", "teemoon", visited.last())
        }
        val main = File("src/main/kotlin").walk().filter { it.isFile && it.extension == "kt" }
        val readers = main.filter { f -> f.name !in setOf("Themes.kt", "ThemeEngine.kt") &&
            Regex("""Themes\.defined|ThemeId\.entries""").containsMatchIn(f.readText()) }.map { it.name }.toList()
        assertEquals("UI that lists the hidden themes", emptyList<String>(), readers)
        for (f in listOf("ThemeRow.kt", "ThemeGrid.kt", "JumpCharacter.kt"))
            assertTrue("$f reads Themes.all", File("src/main/kotlin/ai/teemoon/app/$f").readText().contains("Themes.all"))
    }

    private val samples = (0..200).map { it / 200f }

    @Test fun everyThemeHasAJumpCharacter() { for (t in Themes.defined) assertTrue(t.name, t.character != null) }

    /**
     * The mascot is a value on the character axis (its slots), so a mascot can never sit over a separate jump button: the six
     * animals' characters are their mascots (the later themes' are LaterThemesTest's).
     */
    @Test fun aMascotThemesCharacterIsItsMascot() {
        assertEquals(setOf(ThemeId.MOCHI, ThemeId.NAP_CAT, ThemeId.POND, ThemeId.SLOW_SLOTH,
            ThemeId.AXOLOTL, ThemeId.SHIBA), Themes.all.filter { it.characterIsMascot }.map { it.id }.toSet())
        assertEquals(mapOf(ThemeId.MOCHI to R.drawable.mascot_mochi, ThemeId.NAP_CAT to R.drawable.mascot_nap_cat,
            ThemeId.POND to R.drawable.jump_pond, ThemeId.SLOW_SLOTH to R.drawable.jump_slow_sloth, ThemeId.AXOLOTL to R.drawable.jump_axolotl,
            ThemeId.SHIBA to R.drawable.jump_shiba),
            Themes.all.filter { it.characterIsMascot }.associate { it.id to it.character!!.drawable })
    }

    @Test fun eachThemesReaction() {
        assertEquals(mapOf(ThemeId.TEEMOON to JumpReaction.TIP_AND_DROP, ThemeId.MOCHI to JumpReaction.SQUISH_HOP,
            ThemeId.NAP_CAT to JumpReaction.WAKE_HOP_PAT,
            // round 2 (2026-12-01): the frog leaps, the sloth sways slowly, the axolotl wiggles, the shiba flicks its ears and hops
            ThemeId.POND to JumpReaction.LEAP, ThemeId.SLOW_SLOTH to JumpReaction.SLOW_SWAY, ThemeId.AXOLOTL to JumpReaction.WIGGLE,
            ThemeId.SHIBA to JumpReaction.EAR_FLICK_HOP), Themes.all.associate { it.id to it.character!!.reaction })
    }

    /** Data, not code: the character's code names no theme. */
    @Test fun noThemeIdChecks() {
        val src = File("src/main/kotlin/ai/teemoon/app/JumpCharacter.kt").readText()
        val code = src.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }.joinToString("\n")
        assertFalse(Regex("""ThemeId\.[A-Z]|Themes\.(TEEMOON|BLUE|MONO|COCONUT_CAN|MOCHI|NAP_CAT|CLOUD_SHEEP)|isDefault""").containsMatchIn(code))
    }

    /** The maintainer 2026-12-01: "there's also a chevron visible on the android next to the character that shouldnt be there". Gone, not hidden. */
    @Test fun theCharacterDrawsNoChevron() {
        val src = File("src/main/kotlin/ai/teemoon/app/JumpCharacter.kt").readText()
        val code = src.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }.joinToString("\n")
        assertFalse(Regex("""Chevron\(|JumpBadge|JumpCharacterCue|BADGE""").containsMatchIn(code))
    }

    @Test fun everyReactionStartsAndEndsAtRest() {
        for (k in JumpReaction.entries) {
            assertEquals(k.name, JumpReactions.rest(k), JumpReactions.pose(k, 0f))
            assertEquals(k.name, JumpReactions.rest(k), JumpReactions.pose(k, 1f))
            assertTrue("$k moves", samples.any { JumpReactions.pose(k, it).moves })
            // and lands softly: the last tenth is near rest (no snap back at the end)
            val near = JumpReactions.pose(k, 0.99f)
            assertTrue("$k ends with a jump: $near", kotlin.math.abs(near.dy) < 0.05f && kotlin.math.abs(near.rotation) < 2f)
        }
    }

    /**
     * The character stands whole, in front of the composer, over the send button (the maintainer 2026-12-01): no reaction takes any
     * of its box below the edge it stands on. The box's corners through every pose (offset, scale about the pivot, turn
     * about the pivot), in its own size, stay at or above its foot; the former drops now press down on the edge instead.
     */
    @Test fun noReactionGoesBelowTheEdge() {
        fun lowest(q: JumpPose): Float {
            val px = q.pivotX; val py = q.pivotY
            val r = Math.toRadians(q.rotation.toDouble()); val c = kotlin.math.cos(r).toFloat(); val sn = kotlin.math.sin(r).toFloat()
            return listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f).maxOf { (x, y) ->
                val sx = (x - px) * q.scaleX; val sy = (y - py) * q.scaleY
                py + sx * sn + sy * c + q.dy }
        }
        for (k in JumpReaction.entries) for (p in samples) {
            val q = JumpReactions.pose(k, p)
            assertTrue("$k at $p goes ${lowest(q) - 1f} below the edge: $q", lowest(q) <= 1f + 1e-4f)
        }
        for (k in JumpReaction.entries) assertTrue("$k: the cue stays on the edge", lowest(JumpReactions.cue(k)) <= 1f + 1e-4f)
        assertTrue("the ears flick up", samples.minOf { JumpReactions.pose(JumpReaction.EAR_FLICK_HOP, it).partDy } < -0.05f)
        assertTrue("the straw bobs up", samples.minOf { JumpReactions.pose(JumpReaction.STRAW_BOB, it).partDy } < -0.1f)
        assertTrue("the steam puffs away", samples.minOf { JumpReactions.pose(JumpReaction.STEAM_PUFF, it).partAlpha } < 0.1f)
        assertEquals("the steam shows at rest", 1f, JumpReactions.rest(JumpReaction.STEAM_PUFF).partAlpha, 0f)
        assertTrue("the splash shows", samples.maxOf { JumpReactions.pose(JumpReaction.BOUNCE_AND_SPLASH, it).partAlpha } > 0.9f)
        assertEquals("the splash is hidden at rest", 0f, JumpReactions.rest(JumpReaction.BOUNCE_AND_SPLASH).partAlpha, 0f)
    }

    /**
     * The maintainer's pick (2026-12-01, via pm): "animals PEEK, objects stand WHOLE". The seat is theme data: exactly the eight
     * creatures peek (mochi's bunny, nap cat, cloud sheep, pond's frog, slow sloth, axolotl, shiba, little bao); the objects
     * stand (teemoon's moon; of the themes kept for later, blue's boat, mono's ink drop, the coconut can's coconut, momo's
     * peach, onigiri and boba: LaterThemesTest). 1.2.0 ships six animals, which all peek (cloud sheep kept for later 2026-12-03).
     * Then (the maintainer 2026-12-03 via pm, "ok lets do b3"): teemoon's full moon peeks too, a moonrise at its own depth; every
     * animal keeps the kit's 0.78, except where the kit's seat rule on Android's own drawing says otherwise: mochi 0.767,
     * nap cat 0.771 and shiba 0.793 hide 22% of what Android draws (kit 0.2.4, pm 2026-12-03 (a); CharacterSeatKitTest).
     */
    @Test fun exactlyTheCreaturesAndTheMoonPeek() {
        assertEquals(setOf(ThemeId.MOCHI, ThemeId.NAP_CAT, ThemeId.POND, ThemeId.SLOW_SLOTH, ThemeId.AXOLOTL, ThemeId.SHIBA, ThemeId.TEEMOON),
            Themes.all.filter { it.character!!.seat == CharacterSeat.PEEK }.map { it.id }.toSet())
        assertEquals(emptySet<ThemeId>(), Themes.all.filter { it.character!!.seat == CharacterSeat.STAND }.map { it.id }.toSet())
        val own = mapOf(ThemeId.MOCHI to 0.767f, ThemeId.NAP_CAT to 0.771f, ThemeId.SHIBA to 0.793f)
        for (t in Themes.all.filter { it.id != ThemeId.TEEMOON }) assertEquals(t.name, own[t.id] ?: MascotPlacement.PEEK, t.character!!.peek, 0f)
        assertEquals(0.534f, Themes.TEEMOON.character!!.peek, 0f)
    }

    /**
     * The moon's glow (B3's note: the disc filled #eef0f2, Gaussian blur 1.5 of the 32 box, opacity 0.32, behind it, dark mode
     * only): teemoon alone carries one, on its disc; the blurred edge's profile is the normal CDF (half at the disc's rim).
     */
    /**
     * B3 at the mock's chat size (pm 2026-12-03, "B3 means the mock's size"): the moon's box 76dp (its disc ≈ 52dp), and
     * since pm 2026-12-05 (the maintainer: "the moon icon (and perhaps others) is still oversized when the keyboard is showing") the
     * same 76dp on the empty chat: one size everywhere, the empty chat's 118dp gone.
     */
    @Test fun theMoonIsTheMocksSize() {
        assertEquals(76.dp, Themes.TEEMOON.characterSize())
        val c = Themes.TEEMOON.character!!
        assertEquals("the empty chat draws the chat's size (pm 2026-12-05)", 76.dp, JumpCharacterGeometry.natural(c))
        assertTrue(JumpCharacterGeometry.targetHeight(76.dp, c.seat, c.peek) >= 48.dp && JumpCharacterGeometry.targetWidth(76.dp, c.seat, c.peek) >= 48.dp)
    }

    @Test fun onlyTheMoonGlowsAndItsGlowIsTheArtsNote() {
        assertEquals(CharacterGlow(androidx.compose.ui.graphics.Color(0xFFEEF0F2), 0.5f, 0.5f, 11f / 32f, 1.5f / 32f, 0.32f), Themes.TEEMOON.character!!.glow)
        assertEquals(setOf(ThemeId.TEEMOON), Themes.defined.filter { it.character?.glow != null }.map { it.id }.toSet())
        assertEquals(0.5f, GlowProfile.phi(0f), 1e-6f)
        assertEquals(0.8413f, GlowProfile.phi(1f), 1e-3f); assertEquals(0.0228f, GlowProfile.phi(-2f), 1e-3f)
    }

    /**
     * The strip the composer block reserves is the part above the edge: a stander's whole size; a peeker's
     * MascotPlacement.PEEK of it, the kit's mascot.peekFraction (0.78, the creatures' old look: "It used to be half hidden by
     * the composer which was nice").
     */
    @Test fun theStripIsThePartAboveTheEdge() {
        assertEquals(0.78f, MascotPlacement.PEEK, 0f)
        for (t in Themes.defined) {
            val s = t.characterSize()!!; val c = t.character!!
            assertEquals(t.name, if (c.seat == CharacterSeat.PEEK) s * c.peek else s, JumpCharacterGeometry.visible(s, c.seat, c.peek))
        }
    }

    /**
     * A peeker's visible part is never under the kit's minimum (44dp), at its natural, empty-chat and tightest keyboard sizes;
     * a character whose visible part is shorter by its depth (teemoon's 76dp moon, 41dp above the edge) keeps its own size, never less.
     */
    @Test fun aPeekersVisiblePartIsNeverUnder44() {
        for (t in Themes.defined.filter { it.character!!.seat == CharacterSeat.PEEK }) {
            val c = t.character!!
            for (s in listOf(t.characterSize()!!, JumpCharacterGeometry.fit(t.characterSize()!!, 0f, c.seat, c.peek))) {
                val floor = minOf(43.99f, s.value * c.peek - 0.01f)
                if (s.value < JumpCharacterGeometry.MIN_SIZE.value) assertEquals("${t.name}: smaller by nature, its own size", t.characterSize()!!, s)
                assertTrue("${t.name} at $s: ${JumpCharacterGeometry.visible(s, c.seat, c.peek)}", JumpCharacterGeometry.visible(s, c.seat, c.peek).value >= floor)
            }
        }
    }

    /**
     * Reduce Motion's cue (no beckon then): a static pose while the jump is available. The character stands up a little and
     * leans, in place: it differs from rest, never drops behind the composer, and keeps its scale and parts as they are.
     */
    @Test fun theStillCueIsAStaticPoseThatStandsUp() {
        for (k in JumpReaction.entries) {
            val c = JumpReactions.cue(k); val r = JumpReactions.rest(k)
            assertTrue("$k: the cue differs from rest", c != r && c.moves)
            assertTrue("$k: the cue lifts, a little ($c)", c.dy < 0f && c.dy >= -0.15f && kotlin.math.abs(c.rotation) <= 10f)
            assertEquals(k.name, r.copy(dy = c.dy, rotation = c.rotation), c)
        }
    }

    /**
     * The maintainer 2026-12-02 via pm: "Original idle everywhere" + "Keep the original face". The idle runs unless Reduce Motion;
     * the beckon (scrolled up) adds motion only: every frame of its cycle is the rest pose moved up (never below the edge),
     * nothing scaled, turned, shown or hidden; it starts and ends at rest and reaches [JumpReactions.BECKON_HOP].
     */
    @Test fun theIdleRunsUnlessReduceMotionAndTheBeckonIsMotionOnly() {
        assertTrue(jumpIdles(still = false)); assertFalse(jumpIdles(still = true))
        assertEquals(JumpBeckon.NONE, jumpBeckon(jumpAvailable = false, still = false))
        assertEquals(JumpBeckon.MOVING, jumpBeckon(jumpAvailable = true, still = false))
        assertEquals(JumpBeckon.STILL, jumpBeckon(jumpAvailable = true, still = true))
        for (k in JumpReaction.entries) {
            val r = JumpReactions.rest(k)
            assertEquals(k.name, r, JumpReactions.beckon(k, 0f)); assertEquals(k.name, r, JumpReactions.beckon(k, 1f))
            for (p in samples) {
                val q = JumpReactions.beckon(k, p)
                assertEquals("$k at $p: the beckon moves the whole, nothing else ($q)", r, q.copy(dy = r.dy))
                assertTrue("$k at $p: never below the edge", q.dy <= 0f)
            }
            assertEquals("$k: the hop's top", -JumpReactions.BECKON_HOP, samples.minOf { JumpReactions.beckon(k, it).dy }, 0.002f)
            assertTrue("$k: the beckon rests between its hops", samples.count { JumpReactions.beckon(k, it) == r } > samples.size / 2)
        }
        // the state's pose: the reaction while it plays, else the cue, the hop or rest
        val st = JumpCharacterState()
        assertEquals(JumpReactions.beckon(JumpReaction.SQUISH_HOP, 0.1f), st.pose(JumpReaction.SQUISH_HOP, JumpBeckon.MOVING, 0.1f))
        assertEquals(JumpReactions.rest(JumpReaction.SQUISH_HOP), st.pose(JumpReaction.SQUISH_HOP, JumpBeckon.NONE, 0.1f))
        assertEquals(JumpReactions.cue(JumpReaction.SQUISH_HOP), st.pose(JumpReaction.SQUISH_HOP, JumpBeckon.STILL, 0.1f))
    }

    /** Short, and from the motion tokens: 600 ms at most in every theme; instant under Reduce Motion. */
    @Test fun theReactionIsAMotionTokenOf600MsAtMost() {
        for (t in Themes.defined) {
            val m = MotionSpecs.of(MotionSelect.of(t.motion, onTrustSurface = false, reduce = false))
            assertTrue(t.name, m.reactionMs in 1..600)
            assertEquals(m.reactionMs, (m.reaction<Float>() as androidx.compose.animation.core.TweenSpec<Float>).durationMillis)
            val still = MotionSpecs.of(MotionSelect.of(t.motion, onTrustSurface = false, reduce = true))
            assertEquals(0, still.reactionMs)
            assertTrue(still.reaction<Float>() is androidx.compose.animation.core.SnapSpec<*>)
        }
    }

    @Test fun theTargetIsNeverUnder48() {
        for (t in Themes.defined) {
            val s = t.characterSize()!!; val seat = t.character!!.seat; val peek = t.character.peek
            assertTrue("${t.name} ${JumpCharacterGeometry.targetWidth(s, seat, peek)}", JumpCharacterGeometry.targetWidth(s, seat, peek) >= 48.dp)
            assertTrue("${t.name} ${JumpCharacterGeometry.targetHeight(s, seat, peek)}", JumpCharacterGeometry.targetHeight(s, seat, peek) >= 48.dp)
        }
    }

    /**
     * iOS: a character drawn outside its frame took no taps. The target ([JumpCharacterGeometry.targetWidth] ×
     * [JumpCharacterGeometry.targetHeight], centred on the drawing, its foot on the panel's top edge) holds the drawing's
     * VISIBLE part (above the edge) in each pose it stands in: at rest, the idle's bob at its peak (2 × [MascotMotion.BOB]
     * up), the beckon's hops on top of that peak, and Reduce Motion's leaning cue; and never reaches below the edge, where a peeker's
     * hidden part is. Every theme, its own seat, natural, empty-chat and keyboard-fit sizes.
     */
    @Test fun theTargetHoldsTheVisibleDrawingInEveryStandingPose() {
        val misses = mutableListOf<String>()
        for (t in Themes.defined) {
            val kind = t.character!!.reaction; val seat = t.character.seat; val peek = t.character.peek
            for (s in listOf(t.characterSize()!!, JumpCharacterGeometry.fit(t.characterSize()!!, 0f, seat, peek))) {
                val w = JumpCharacterGeometry.targetWidth(s, seat, peek).value; val h = JumpCharacterGeometry.targetHeight(s, seat, peek).value
                val edge = JumpCharacterGeometry.visible(s, seat, peek).value
                // the idle's bob at its top, the beckon's hop over it (every frame of the cycle), and Reduce Motion's cue
                val hops = (0..100).map { Triple("hop at ${it / 100f}", JumpReactions.beckon(kind, it / 100f), -2 * MascotMotion.BOB.value) }
                for ((name, pose, bob) in listOf(Triple("rest", JumpReactions.rest(kind), 0f), Triple("bob", JumpReactions.rest(kind), -2 * MascotMotion.BOB.value),
                    Triple("cue", JumpReactions.cue(kind), 0f)) + hops) {
                    // the posed box cut at the edge, in the box's own dp (the edge at y = edge, the target's foot on it)
                    val pts = drawnCorners(s.value, pose, bob, edge)
                    if (pts.isEmpty()) misses += "${t.name} at $s, $name: nothing above the edge"
                    for (c in pts) {
                        val inX = kotlin.math.abs(c.x - s.value / 2) <= w / 2 + 0.01f
                        val inY = c.y >= edge - h - 0.01f && c.y <= edge + 0.01f
                        if (!inX || !inY) misses += "${t.name} at $s, $name: point (${c.x}, ${c.y}) outside the ${w} × ${h} target"
                    }
                }
            }
        }
        assertTrue(misses.joinToString("\n"), misses.isEmpty())
    }

    @Test fun theSnapshotsPinnedStripIsTheDefaultsCharacters() =
        assertEquals(JUMP_STRIP_MDPI, kotlin.math.round(JumpCharacterGeometry.visible(Themes.TEEMOON.characterSize()!!, Themes.TEEMOON.character!!.seat, Themes.TEEMOON.character.peek).value).toInt())

    /** The keyboard up: the character shrinks to keep the band, never under its minimum, never hidden, never grown. */
    @Test fun theCharacterShrinksForAShortBandAndNeverHides() {
        for (t in Themes.defined) {
            val n = t.characterSize()!!; val seat = t.character!!.seat; val peek = t.character.peek
            assertEquals(t.name, n, JumpCharacterGeometry.fit(n, 900f, seat, peek))
            for (band in listOf(0f, -100f, 120f, 220f, 240f)) {
                val f = JumpCharacterGeometry.fit(n, band, seat, peek)
                assertTrue("${t.name} at $band: $f", f <= n && f >= minOf(n, JumpCharacterGeometry.minSize(seat, peek)))
                assertTrue(JumpCharacterGeometry.targetWidth(f, seat, peek) >= 48.dp && JumpCharacterGeometry.targetHeight(f, seat, peek) >= 48.dp)
                // the band keeps MIN_BAND under the strip (the part above the edge) while the size is above its minimum
                if (f > JumpCharacterGeometry.minSize(seat, peek) + 0.01.dp && f < n) assertEquals("${t.name} at $band", band - MascotPlacement.MIN_BAND.value, JumpCharacterGeometry.visible(f, seat, peek).value, 0.01f)
            }
        }
        assertEquals("kit 0.1.6: never under 44", 44.dp, JumpCharacterGeometry.fit(62.dp, 0f, CharacterSeat.STAND))
        assertEquals("a peeker's visible part never under 44", 44f, JumpCharacterGeometry.visible(JumpCharacterGeometry.fit(62.dp, 0f, CharacterSeat.PEEK), CharacterSeat.PEEK).value, 0.01f)
        assertEquals("a character smaller by nature keeps its size", 40.dp, JumpCharacterGeometry.fit(40.dp, 0f, CharacterSeat.STAND))
    }

    /**
     * One size in every state (pm 2026-12-05, after the maintainer: "the moon icon (and perhaps others) is still oversized when the
     * keyboard is showing"): the character rests at its chat size on an empty chat and in a chat, so neither the keyboard
     * (pm 2026-12-03: "Character shrinks when keyboard showing") nor the first send changes it. The moon 76dp, the animals 62dp.
     */
    @Test fun theRestSizeIsTheChatsInEveryState() {
        for (t in Themes.all) {
            val c = t.character!!
            assertEquals(t.name, t.characterSize(), JumpCharacterGeometry.natural(c))
            assertEquals(t.name, c.mascot?.peek ?: c.size, JumpCharacterGeometry.natural(c))   // the chat's size, never the empty chat's slot
        }
        assertEquals(76.dp, JumpCharacterGeometry.natural(Themes.TEEMOON.character!!)); assertEquals(62.dp, JumpCharacterGeometry.natural(Themes.MOCHI.character!!))
    }

    // ── the switch ──────────────────────────────────────────────────────────────────────────────────────────────────

    /** The switch saves through AppSettings.appTheme, the setter the appearance page's theme cards call. */
    @Test fun theSwitchPreviewsThenSavesAsTheAppearancePageDoes() {
        val settings = AppSettings(InMemoryPrefs())
        val s = ThemeSwitcher(saved = { settings.appTheme }, save = { settings.appTheme = it })
        assertEquals(ThemeId.TEEMOON, s.shown)
        s.preview(ThemeId.MOCHI)
        assertEquals(ThemeId.MOCHI, s.shown); assertEquals("a preview is not saved", ThemeId.TEEMOON, settings.appTheme)
        s.preview(null); assertEquals(ThemeId.TEEMOON, s.shown)
        s.preview(ThemeId.POND); s.commit(ThemeId.POND)
        assertEquals(ThemeId.POND, settings.appTheme); assertNull(s.preview); assertEquals(ThemeId.POND, s.shown)
    }

    @Test fun nextAndPreviousFollowTheAppearanceOrderAndWrap() {
        val settings = AppSettings(InMemoryPrefs())
        val s = ThemeSwitcher(saved = { settings.appTheme }, save = { settings.appTheme = it })
        assertEquals(Themes.all[1].id, s.step(+1)); assertEquals(Themes.all[1].id, settings.appTheme)
        assertEquals(Themes.all[0].id, s.step(-1))
        assertEquals(Themes.all.last().id, s.step(-1)); assertEquals(Themes.all.last().id, settings.appTheme)
    }

    /** Approved: the maintainer via pm 2026-11-30, AskUserQuestion "Yes, as written". A change here is a new go. */
    @Test fun theApprovedActionLabels() {
        assertEquals("next theme", ThemeSwitchCopy.NEXT)
        assertEquals("previous theme", ThemeSwitchCopy.PREVIOUS)
    }
}

/**
 * The outline of a [size]-dp character's box as its graphicsLayer draws it in [pose] with the beckon's [bob] (dp, up is
 * negative): scale and turn about the pivot, then the translation; box coordinates. Cut at the panel's top edge, [edge] dp
 * below the box's top (the box's [size] for a stander, MascotPlacement.PEEK of it for a peeker): the corners above it and
 * the points where the box's sides cross it (below it the drawing is over or behind the panel, not in the transcript).
 * Compose's own Matrix, so the target's formula is checked against a different computation.
 */
internal fun drawnCorners(size: Float, pose: JumpPose, bob: Float, edge: Float = size): List<androidx.compose.ui.geometry.Offset> {
    val ox = pose.pivotX * size; val oy = pose.pivotY * size
    val m = androidx.compose.ui.graphics.Matrix().apply {
        translate(ox + pose.dx * size, oy + pose.dy * size + bob); rotateZ(pose.rotation); scale(pose.scaleX, pose.scaleY); translate(-ox, -oy)
    }
    val ring = listOf(0f to 0f, size to 0f, size to size, 0f to size).map { (x, y) -> m.map(androidx.compose.ui.geometry.Offset(x, y)) }
    val out = ArrayList<androidx.compose.ui.geometry.Offset>()
    for (i in ring.indices) {
        val a = ring[i]; val b = ring[(i + 1) % ring.size]
        if (a.y <= edge) out += a
        if ((a.y < edge) != (b.y < edge) && a.y != b.y) out += androidx.compose.ui.geometry.Offset(a.x + (b.x - a.x) * (edge - a.y) / (b.y - a.y), edge)
    }
    return out
}
