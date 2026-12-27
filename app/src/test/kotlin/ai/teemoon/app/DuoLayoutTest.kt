//  (A2, the maintainer "Accept a2" 2026-12-15): the expanded-width layout's pure half — when the window is expanded, where the
// split sits, how wide the reading column's gutter is, how each sheet presents, and what back does. Android leads; iOS is
// building the same spec as a NavigationSplitView (ports.json names the Swift files this will track).
package ai.teemoon.app

import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuoLayoutTest {


    // ── the width class ──────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun expandedStartsAtMaterialsExpandedWidth() {
        assertFalse("a phone", DuoLayout.expanded(411f, 915f))
        assertFalse("medium (a foldable's inner portrait, a small tablet)", DuoLayout.expanded(700f, 900f))
        assertFalse(DuoLayout.expanded(839.9f, 700f))
        assertTrue(DuoLayout.expanded(840f, 700f))
        assertTrue("a tablet in landscape", DuoLayout.expanded(1280f, 800f))
    }

    /** Two panes only where the shorter side is 600 dp too: a large phone on its side keeps the phone layout. */
    @Test fun aLargePhoneOnItsSideKeepsThePhoneLayout() {
        assertFalse("a large phone", DuoLayout.expanded(440f, 956f))
        assertFalse("the same phone on its side", DuoLayout.expanded(956f, 440f))
        assertTrue("the Duo unfolded", DuoLayout.expanded(951f, 669f))
        assertFalse("the Duo unfolded, upright", DuoLayout.expanded(669f, 951f))
        assertFalse(DuoLayout.expanded(956f, 599.9f)); assertTrue(DuoLayout.expanded(956f, 600f))
    }

    // ── the split ────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun withNoHingeTheListIs375FromA900dpWindowAnd320Below() {
        //  call 3 (2026-12-18): Messages' 375 dp sidebar once the window is at least 900 dp wide; today's 320 below
        assertEquals(DuoLayout.Split(375.dp, 0.dp), DuoLayout.split(951f, null))
        assertEquals(DuoLayout.Split(375.dp, 0.dp), DuoLayout.split(1280f, null))
        assertEquals(DuoLayout.Split(375.dp, 0.dp), DuoLayout.split(900f, null))
        assertEquals(DuoLayout.Split(320.dp, 0.dp), DuoLayout.split(899.9f, null))
        assertEquals(DuoLayout.Split(320.dp, 0.dp), DuoLayout.split(840f, null))
    }

    @Test fun aVerticalHingeCarriesTheSplit() {
        // the Duo 2: two 1344 px screens and a 84 px hinge at 2.5x — 537.6 dp, a 33.6 dp gap, 537.6 dp
        val duo = DuoLayout.Hinge(leftDp = 537.6f, rightDp = 571.2f, vertical = true)
        val s = DuoLayout.split(1108.8f, duo)
        assertEquals(537.6f, s.list.value, 0.01f)
        assertEquals(33.6f, s.spacer.value, 0.01f)
        // a fold with no gap (a book-style foldable): the split sits on the crease, no spacer
        assertEquals(DuoLayout.Split(475.5.dp, 0.dp), DuoLayout.split(951f, DuoLayout.Hinge(475.5f, 475.5f, vertical = true)))
    }

    @Test fun aHorizontalHingeOrOneOutsideTheWindowIsIgnored() {
        assertEquals(DuoLayout.Split(375.dp, 0.dp), DuoLayout.split(951f, DuoLayout.Hinge(0f, 951f, vertical = false)))
        assertEquals(DuoLayout.Split(375.dp, 0.dp), DuoLayout.split(951f, DuoLayout.Hinge(-10f, 0f, vertical = true)))
        assertEquals(DuoLayout.Split(375.dp, 0.dp), DuoLayout.split(951f, DuoLayout.Hinge(951f, 960f, vertical = true)))
    }

    // ── the reading column ───────────────────────────────────────────────────────────────────────────────────────────

    @Test fun theColumnIsThePaneLess24ASideThen85PercentOfIt() {
        for ((pane, column) in listOf(575 to 527f, 720 to 672f, 951 to 903f, 1000 to 952f, 1001 to 850.85f, 1200 to 1020f, 1376 to 1100f)) {
            assertEquals("a $pane dp pane", column, DuoLayout.columnWidth(pane.dp).value, 0.01f)
            assertEquals("a $pane dp pane: centred", (pane - column) / 2 - 24f, DuoLayout.readingGutter(pane.dp).value, 0.01f)
        }
    }

    /** A slide that widens the chat only ever widens its column, also past 1000 dp where the rule itself steps down; and back. */
    @Test fun theColumnNeverTurnsBackDuringASlide() {
        for ((from, to) in listOf(576 to 951, 925 to 1300, 1001 to 1376, 951 to 561, 1300 to 910)) {
            val s = ColumnSlide()
            assertEquals(DuoLayout.columnWidth(from.dp), s.column(from.dp, from.dp))
            val widths = (0..20).map { s.column((from + (to - from) * it / 20f).dp, to.dp).value }
            assertEquals("$from to $to: starts where it was", DuoLayout.columnWidth(from.dp).value, widths.first(), 0.01f)
            assertEquals("$from to $to: ends on the rule", DuoLayout.columnWidth(to.dp).value, widths.last(), 0.01f)
            assertTrue("$from to $to: turned back: $widths", widths.zipWithNext().all { (a, b) -> if (to > from) b >= a - 0.01f else b <= a + 0.01f })
        }
    }

    // ── how each sheet presents ─────────────────────────────────────────────────────────────────────────────────────

    @Test fun atExpandedWidthWhereAndTrustAreTheInspectorAndTheListTheSidebar() {
        //  V2 (2026-12-19): where (A2's popover) and trust (A2's dialog) share the trailing inspector
        assertEquals(DuoLayout.Presentation.INSPECTOR, DuoLayout.presentation(Route.Where, null, expanded = true))
        assertEquals("the reasoning levels push inside the inspector", DuoLayout.Presentation.INSPECTOR, DuoLayout.presentation(Route.ReasoningLevels, null, expanded = true))
        assertEquals(DuoLayout.Presentation.INSPECTOR, DuoLayout.presentation(Route.Trust, null, expanded = true))
        assertEquals(DuoLayout.Presentation.SIDEBAR, DuoLayout.presentation(Route.Threads, null, expanded = true))
        assertEquals("#35 V2: settings take the window as two columns", DuoLayout.Presentation.COLUMNS, DuoLayout.presentation(Route.Settings, null, expanded = true))
        assertEquals(DuoLayout.Presentation.NONE, DuoLayout.presentation(null, null, expanded = true))
    }

    @Test fun aFormIsAPageOfWhatOpenedItAndBrowseModelsIsAPopover() {
        // a download: sheet B over the inspector, which stays (as the sheet kept the where sheet)
        listOf(Route.Browse("p"), Route.Download("p")).forEach { b ->
            assertEquals("$b", DuoLayout.Presentation.INSPECTOR, DuoLayout.presentation(Route.Where, b, expanded = true))
        }
        // add / edit a place: a page of the inspector, of the settings' page column, or a sheet of its own over the chat (one sheet at a time)
        for ((opener, p) in listOf(null to DuoLayout.Presentation.INSPECTOR, Route.Where to DuoLayout.Presentation.INSPECTOR, Route.Trust to DuoLayout.Presentation.INSPECTOR,
            Route.CloudKeyPicker to DuoLayout.Presentation.COLUMNS, Route.Chat("t") to DuoLayout.Presentation.SHEET))
            for (form in listOf(Route.AddPlace(null, null), Route.EditPlace("p")))
                assertEquals("$form from $opener", p, DuoLayout.presentation(FormOpener.surface(form, opener), FormOpener.sheetB(form), expanded = true))
        assertEquals("autodetect is a page of settings too", DuoLayout.Presentation.COLUMNS, DuoLayout.presentation(Route.AddKeys, null, expanded = true))
        assertEquals("browse models: a small picker, the popover off the chip", DuoLayout.Presentation.POPOVER, DuoLayout.presentationB(Route.Browse("p"), expanded = true))
        assertEquals("compact: today's sheet", DuoLayout.Presentation.SHEET, DuoLayout.presentationB(Route.Browse("p"), expanded = false))
        assertEquals(DuoLayout.Presentation.NONE, DuoLayout.presentationB(null, expanded = true))
        // the first-run push to the key form's provider picker is sheet A of its own: a sheet
        assertEquals(DuoLayout.Presentation.SHEET, DuoLayout.presentation(Route.CloudKeyPicker, null, expanded = true, firstRunPush = true))
        assertEquals(DuoLayout.Presentation.SHEET, DuoLayout.presentation(Route.AddKeys, null, expanded = true, firstRunPush = true))
    }

    // ── back ─────────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun atExpandedWidthBackFromTheChatNeverOpensTheList() {
        assertFalse(DuoLayout.backEnabled(Route.Chat("t"), expanded = true))
        assertFalse(DuoLayout.chatBackOpensList(expanded = true))
        // a sheet over the chat still pops
        assertTrue(DuoLayout.backEnabled(Route.Where, expanded = true))
        assertTrue(DuoLayout.backEnabled(Route.Trust, expanded = true))
    }

    @Test fun backDoesNotTouchTheFold() {
        val fold = SidebarFold()
        fold.toggle()
        assertTrue(fold.folded)
        // back from the chat at expanded width is the activity's (it leaves); nothing here reopens the list
        assertFalse(DuoLayout.backEnabled(Route.Chat("t"), expanded = true))
        assertTrue("still folded", fold.folded)
    }

    // ── the fold ─────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun theListStartsShownAndTheToggleFoldsAndUnfoldsIt() {
        val fold = SidebarFold()
        assertFalse(fold.folded)
        fold.toggle(); assertTrue(fold.folded)
        fold.toggle(); assertFalse(fold.folded)
        fold.toggle(); fold.show(); assertFalse("a way to the list (the incident sheet's link) unfolds it", fold.folded)
    }

    @Test fun theFoldSurvivesRotationAndProcessDeath() {
        val scope = SaverScope { true }
        val folded = SidebarFold().apply { toggle() }
        val saved = with(SidebarFold.saver) { scope.save(folded) }!!
        assertTrue(SidebarFold.saver.restore(saved)!!.folded)
        val shown = with(SidebarFold.saver) { scope.save(SidebarFold()) }!!
        assertFalse(SidebarFold.saver.restore(shown)!!.folded)
    }

    // ── compact and medium width: today's phone layout, exactly ─────────────────────────────────────────────────────

    @Test fun belowExpandedEverySheetIsTodaysSheetAndBackIsTodays() {
        val routes = RouteCodec.CRAWL_SAMPLES.map { RouteCodec.decode(it)!! } + listOf(Route.Chat("t"), Route.ReasoningLevels)
        for (r in routes) {
            val a = FormOpener.sheetA(r); val b = FormOpener.sheetB(r)
            assertEquals("$r", if (a == null) DuoLayout.Presentation.NONE else DuoLayout.Presentation.SHEET, DuoLayout.presentation(a, b, expanded = false))
            // MainActivity's rule before : enabled = route != null && route != Route.Threads
            assertEquals("$r", r != Route.Threads, DuoLayout.backEnabled(r, expanded = false))
        }
        assertFalse(DuoLayout.backEnabled(null, expanded = false))
        assertTrue("the chat's back opens the list, as today", DuoLayout.chatBackOpensList(expanded = false))
    }
}
