// The expert screen's token pairs (q14, the maintainer's pick "B", pm 2026-11-29): every text the audit block and the exposure caption
// draw at 4.5:1 and every glyph at 3:1, on the evidence card, light and dark (the sheet's elevated palette).
package ai.teemoon.app

import ai.teemoon.confidential.AuditVerdictClass
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertColoursContrastTest {
    private fun contrast(a: Color, b: Color): Double {
        val (la, lb) = a.luminance().toDouble() to b.luminance().toDouble()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    @Test fun everyExpertPairReadsAtItsFloorInBothModes() {
        val failing = listOf(TeemoonPalette.light(AppTintColor.ORANGE), TeemoonPalette.dark(AppTintColor.ORANGE).elevated()).flatMap { p ->
            val m = if (p.dark) "dark" else "light"; val card = ExpertColours.card(p)
            fun on(fill: Color?) = fill?.compositeOver(card) ?: card
            val pairs = mutableListOf<Triple<String, Double, Double>>()
            for (c in AuditVerdictClass.entries + listOf<AuditVerdictClass?>(null)) {
                pairs += Triple("$m verdict ${c ?: "unknown"} word", contrast(ExpertColours.verdictText(p, c), on(ExpertColours.verdictFill(p, c))), 4.5)
                ExpertColours.verdictDot(p, c)?.let { pairs += Triple("$m verdict ${c ?: "unknown"} dot", contrast(it, card), 3.0) }
            }
            val exposure = on(ExpertColours.exposureFill(p))
            pairs += Triple("$m exposure text", contrast(ExpertColours.exposureText(p), exposure), 4.5)
            pairs += Triple("$m exposure glyph", contrast(ExpertColours.exposureGlyph(p), exposure), 3.0)
            val audit = on(ExpertColours.auditFill(p))
            pairs += Triple("$m audit title", contrast(p.label, audit), 4.5)
            pairs += Triple("$m audit note", contrast(p.secondaryLabel, audit), 4.5)
            pairs += Triple("$m audit glyph", contrast(ExpertColours.auditGlyph(p), audit), 3.0)
            pairs += Triple("$m audit chevron", contrast(ExpertColours.auditTrailing(p), audit), 3.0)
            pairs += Triple("$m warning text", contrast(p.orange, card), 4.5)
            pairs += Triple("$m metadata (ink2)", contrast(p.secondaryLabel, card), 4.5)
            pairs.filter { it.second < it.third }.map { "${it.first} ${"%.2f".format(it.second)}" }
        }
        assertTrue("under the floor → $failing", failing.isEmpty())
    }
}
