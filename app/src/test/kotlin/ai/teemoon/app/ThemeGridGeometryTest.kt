package ai.teemoon.app

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The appearance grid's columns (ThemeGrid.kt, the maintainer's pick "A", 2026-12-01): two while the scaled chat's 17 sp body reads
 * at 6 sp × the font scale or more, else one. The measures behind the threshold are in ThemeGridGeometry's comment.
 */
class ThemeGridGeometryTest {
    private val g = ThemeGridGeometry

    @Test fun aPixelAt411dpHasTwoColumnsAtFont1AndOneAt2() {
        assertEquals(2, g.columns(411.dp, 1f))
        assertEquals(2, g.columns(411.dp, 1.3f))
        assertEquals(1, g.columns(411.dp, 1.5f))
        assertEquals(1, g.columns(411.dp, 2f))
    }

    @Test fun theThresholdIsWhereTheMiniBodyDropsUnder6spTimesTheFontScale() {
        assertEquals(6f, g.MIN_BODY_SP)
        assertEquals(17f, g.BODY_SP)
        // 411 dp: two 183.5 dp cells, a 0.51 scale, the body at 8.66 sp — two columns up to font scale 1.44
        assertEquals(183.5f, g.cellWidth(411.dp, 2).value, 0.01f)
        assertTrue(g.reads(g.cellWidth(411.dp, 2), 1.44f)); assertTrue(!g.reads(g.cellWidth(411.dp, 2), 1.45f))
        // 360 dp: two 158 dp cells, 0.44 — the switch at 1.24
        assertTrue(g.reads(g.cellWidth(360.dp, 2), 1.24f)); assertTrue(!g.reads(g.cellWidth(360.dp, 2), 1.25f))
        assertEquals(2, g.columns(360.dp, 1f)); assertEquals(1, g.columns(360.dp, 1.3f))
    }

    @Test fun aFontScaleUnder1NeverAddsColumnsAndOneColumnStaysReadable() {
        assertEquals(g.columns(411.dp, 1f), g.columns(411.dp, 0.85f))
        // one column: the mini capped at 300 dp, which still reads at font 2.0 (0.83 scale, 14 sp ≥ 12)
        assertEquals(300f, g.miniWidth(411.dp, 1).value, 0.01f)
        assertTrue(g.reads(g.miniWidth(411.dp, 1), 2f))
        assertTrue(g.reads(g.miniWidth(320.dp, 1), 2f))
    }
}
