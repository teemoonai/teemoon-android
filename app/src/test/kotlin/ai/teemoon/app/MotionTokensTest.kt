// Every animation takes its spec from the motion tokens (card motion-pass item 9; themes' motion, variants/120-motion,
// The maintainer in pm 2026-11-30). A spec written at a call site, or an animation left on Compose's default spec, fails here; the
// allow-list names each exception and why it is not a feel.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MotionTokensTest {
    private val sources = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "Motion.kt" }.toList()
    /** A spec literal: tween( spring( infiniteRepeatable( keyframes( or a durationMillis number. */
    private val literal = Regex("""\b(tween|spring|infiniteRepeatable|keyframes)\s*[<(]|\bdurationMillis\s*=\s*\d""")
    /** An animation on Compose's default spec: animate*AsState with only a target, an empty fadeIn()/fadeOut() (not the token's own motion.fadeIn()), a spec-less slide. */
    private val defaulted = Regex("""\banimate(Float|Dp|Color|Int|Offset|Size|Value)AsState\(\s*[^,()]+\s*(,\s*label\s*=[^)]*)?\)|(?<![Mm]otion\.)\b(fadeIn|fadeOut|scaleIn|scaleOut|expandVertically|shrinkVertically)\(\s*\)|\bslide(In|Out)(Vertically|Horizontally)\s*\{""")

    /**
     * "file:the line's own text, trimmed" → why it is not a token. Empty today: every site takes a token. Add here, with a
     * reason, only for a measured performance constant or a platform-owned animation (not a feel).
     */
    private val allow = mapOf<String, String>()

    private fun scan(re: Regex) = sources.flatMap { f -> f.readLines().mapIndexedNotNull { i, line ->
        val code = line.substringBefore("//")
        val doc = line.trimStart().let { it.startsWith("*") || it.startsWith("/*") }
        if (!doc && re.containsMatchIn(code) && "${f.name}:${line.trim()}" !in allow) "${f.name}:${i + 1}: ${line.trim()}" else null
    } }

    @Test fun noSpecIsTunedAtItsCallSite() {
        assertTrue("the sources were found from ${File(".").absolutePath}", sources.size > 50)
        val hits = scan(literal)
        assertEquals("specs outside Motion.kt — take a motion token:\n" + hits.joinToString("\n"), emptyList<String>(), hits)
    }

    @Test fun noAnimationIsLeftOnComposesDefault() {
        val hits = scan(defaulted)
        assertEquals("animations on Compose's default spec — give them a motion token:\n" + hits.joinToString("\n"), emptyList<String>(), hits)
    }

    /** teemoon's motion is today's, number for number (its goldens and the motion check must not move). */
    @Test fun teemoonIsTodaysMotion() {
        val m = Themes.TEEMOON.motion
        assertEquals(ThemeMotion.STANDARD, m)
        assertEquals(listOf(150, 200, 300), listOf(m.shortMs, m.mediumMs, m.longMs))
        assertEquals(Curve(0.05f, 0.7f, 0.1f, 1f), m.enter); assertEquals(Curve(0.3f, 0f, 0.8f, 0.15f), m.exit); assertEquals(Curve(0.2f, 0f, 0f, 1f), m.standard)
        assertEquals(SpringTokens(1f, 400f), m.spatial); assertEquals(SpringTokens(0.7f, 322.3f), m.playful); assertEquals(SpringTokens(1f, 1500f), m.quick)
        assertEquals(EnterStyle.FADE, m.style)
    }

    /** The spatial token never bounces in teemoon: a size or a place that overshoots and comes back is the strip's old spring. */
    @Test fun spatialHasNoBounce() =
        assertEquals(1f, (MotionSpecs.of(ThemeMotion.STANDARD).spatial<Float>() as androidx.compose.animation.core.SpringSpec<Float>).dampingRatio)

    /** 1.2.0: every theme ships teemoon's set (per-theme feel waits for signature moments; pm 2026-11-30). */
    @Test fun everyThemeShipsTeemoonsSet() {
        for (t in Themes.defined) assertEquals(t.name, ThemeMotion.STANDARD, t.motion)
    }

    /**
     * Reduce Motion: NO movement (iOS's behaviour). Every spring, slide, scale and shake is instant (a snap); only fades
     * keep their time; an arrival is a plain fade with no slide or scale.
     */
    @Test fun reduceMotionMovesNothing() {
        for (t in Themes.defined) {
            val m = MotionSpecs.of(MotionSelect.of(t.motion, onTrustSurface = false, reduce = true))
            assertTrue("${t.name}: still under Reduce Motion", m.still)
            for ((job, spec) in listOf("spatial" to m.spatial<Float>(), "playful" to m.playful<Float>(), "quick" to m.quick<Float>(),
                    "axisSlide" to m.axisSlide<Float>(), "shake" to m.shake<Float>()))
                assertTrue("${t.name}: $job moves under Reduce Motion ($spec)", spec is androidx.compose.animation.core.SnapSpec<*>)
            assertEquals("${t.name}: an arrival is a plain fade", androidx.compose.animation.fadeIn(m.fadeIn()), m.enter())
            assertEquals("${t.name}: a leaving is a plain fade", androidx.compose.animation.fadeOut(m.fadeOut()), m.exit())
            assertEquals("${t.name}: fades keep teemoon's time", 200, (m.fadeIn<Float>() as androidx.compose.animation.core.TweenSpec<Float>).durationMillis)
        }
    }

    /** A trust screen or sheet moves plainly whatever the theme: teemoon's motion, and under Reduce Motion its still form. */
    @Test fun trustSurfacesMovePlainly() {
        for (t in Themes.defined) {
            assertEquals(t.name, ThemeMotion.STANDARD, MotionSelect.of(t.motion, onTrustSurface = true, reduce = false))
            assertEquals(t.name, ThemeMotion.STANDARD.reduced(), MotionSelect.of(t.motion, onTrustSurface = true, reduce = true))
        }
    }

    /** The chat title's E2EE lock and its caption take TrustMotion (teemoon's, always), never the theme's Motion. */
    @Test fun theTitlesLockAndCaptionTakeTrustMotion() {
        val chat = File("src/main/kotlin/ai/teemoon/app/ChatScreen.kt").readText()
        val lock = chat.substring(chat.indexOf("internal fun VerifyingLock("), chat.indexOf("internal fun VerifyingLock(") + 1500)
        assertTrue("VerifyingLock reads TrustMotion", "val motion = TrustMotion" in lock)
        assertTrue("VerifyingLock never reads the theme's Motion", !Regex("""(?<![A-Za-z])Motion\.""").containsMatchIn(lock.substringBefore("val alpha")))
        val kit = File("src/main/kotlin/ai/teemoon/app/DesignKit.kt").readText()
        val caption = kit.substring(kit.indexOf("subtitle?.let { caption ->"), kit.indexOf("subtitle?.let { caption ->") + 600)
        assertTrue("the title's caption reads TrustMotion", "val trustMotion = TrustMotion" in caption && "trustMotion.axisFadeIn()" in caption)
    }
}
