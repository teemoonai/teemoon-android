// design: #35 A2, "the sidebar idiom" (docs/design/35-unfolded-videos/A2/README.md on design/35-unfolded-variants (iOS v1.3.0);
// The maintainer "Accept a2", 2026-12-15) — ANDROID LEADS. iOS is building the same spec in parallel as a NavigationSplitView; the
// Swift files this will track are named in ports.json.
//
// At EXPANDED width (the Duo unfolded, 951×669 dp; tablets and other foldables at ≥ 840 dp and 600 dp on the short side) the chats list is a sidebar
// beside the chat, folded and unfolded by a toggle in the chat's leading slot; the where sheet is a popover off the where
// chip; #35 V2: where and trust ("who can read this?") share the trailing inspector, settings are two columns (#35 V2, the design lead's pick
// 2026-12-19; design/35-variants/). Compact and medium width keep the phone layout exactly: every function here answers
// today's value when `expanded` is false (DuoLayoutTest.belowExpandedEverySheetIsTodaysSheetAndBackIsTodays).
package ai.teemoon.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp

internal object DuoLayout {
    /** Material's expanded window class starts at 840 dp (WindowSizeClass); medium (600–839) keeps the phone layout. */
    const val EXPANDED_MIN_WIDTH_DP = 840f
    /** And the window's shorter side: a large phone on its side is 840 dp wide but about 440 tall, and keeps the phone layout (2026-12-27). */
    const val EXPANDED_MIN_SHORT_SIDE_DP = 600f
    /**
     * The sidebar: 320 dp. A's pane was already 320; its titles truncated because of the sheet's boxed cards and padding,
     * not the width. Plain rows fit most titles (A2 README, "What changed from A" 2). Material's list pane is 360.
     */
    val LIST: Dp = 320.dp
    /**
     * The chat's column, the transcript and the message box on the same edges (2026-12-27; it was 720 dp at most, so hiding the list barely
     * widened it): the whole pane less [COLUMN_EDGE] a side up to a [COLUMN_WHOLE_TO] pane; above, [COLUMN_SHARE] of it, [COLUMN_MAX] at most.
     */
    val COLUMN_EDGE: Dp = 24.dp
    val COLUMN_WHOLE_TO: Dp = 1000.dp
    const val COLUMN_SHARE = 0.85f
    val COLUMN_MAX: Dp = 1100.dp
    /** The where popover: the design's 400 × 460 dp, shorter when the chip sits higher than that. */
    val POPOVER_WIDTH: Dp = 400.dp
    val POPOVER_MAX_HEIGHT: Dp = 460.dp
    /**
     * #35 polish (pm's design calls, 2026-12-18; measured on the iPhone Duo simulator unfolded, 951 x 669 pt, the same day):
     * ONE top band across both panes, 58 dp below the status bar, and every bar item in it — the sidebar's toggle, title,
     * filter and compose, the chat's title block, settings and (folded) toggle and compose — centred on the band's one line
     * (Apple Messages and teemoon iOS: 58 pt, every item on y 48). DuoBandAlignmentTest reads the bounds and holds ±0.5 dp.
     */
    val BAR: Dp = 58.dp
    /** The sidebar widens to Messages' 375 dp once the window is at least 900 dp wide (pm call 3); below, [LIST] as before. */
    const val WIDE_LIST_MIN_WIDTH_DP = 900f
    val LIST_WIDE: Dp = 375.dp
    /**
     * The open chat's row (pm call 4, replacing A2's 20 % wash): the accent as a fill, inset 20 dp from each side of the
     * sidebar, white title and meta text on it. The rows' text keeps one leading edge whether selected or not
     * ([SELECTION_INSET] + [ROW_PADDING]); the section headers start there too.
     */
    val SELECTION_INSET: Dp = 20.dp
    val ROW_PADDING: Dp = 12.dp

    fun listWidth(windowWidthDp: Float): Dp = if (windowWidthDp >= WIDE_LIST_MIN_WIDTH_DP) LIST_WIDE else LIST

    /** A folding feature in window dp: its left and right edges, and whether it runs top to bottom. */
    data class Hinge(val leftDp: Float, val rightDp: Float, val vertical: Boolean)
    /** The list pane's width and the gap after it (a hinge's physical width; 0 on a crease or no hinge). */
    data class Split(val list: Dp, val spacer: Dp)

    fun expanded(windowWidthDp: Float, windowHeightDp: Float): Boolean =
        windowWidthDp >= EXPANDED_MIN_WIDTH_DP && minOf(windowWidthDp, windowHeightDp) >= EXPANDED_MIN_SHORT_SIDE_DP

    /**
     * A vertical hinge inside the window carries the split: the list is the screen left of it and the chat starts after
     * it, so no row is cut by the Duo's gap (pm 2026-12-15). With no hinge, or a horizontal one, the list is [listWidth].
     */
    fun split(windowWidthDp: Float, hinge: Hinge?): Split {
        if (hinge == null || !hinge.vertical || hinge.leftDp <= 0f || hinge.rightDp >= windowWidthDp) return Split(listWidth(windowWidthDp), 0.dp)
        return Split(hinge.leftDp.dp, (hinge.rightDp - hinge.leftDp).coerceAtLeast(0f).dp)
    }

    /** The chat's column in a pane this wide. */
    fun columnWidth(paneWidth: Dp): Dp = if (paneWidth <= COLUMN_WHOLE_TO) (paneWidth - COLUMN_EDGE * 2).coerceAtLeast(0.dp) else (paneWidth * COLUMN_SHARE).coerceAtMost(COLUMN_MAX)

    /** The gutter outside [COLUMN_EDGE] that centres a column [column] wide in its pane. */
    fun readingGutter(paneWidth: Dp, column: Dp = columnWidth(paneWidth)): Dp = ((paneWidth - column) / 2 - COLUMN_EDGE).coerceAtLeast(0.dp)

    /**
     * How sheet A (and B over it) presents. Below expanded width every sheet is today's sheet.
     * #35 V2 (the design lead's pick, 2026-12-19): at expanded width "who can read this?" (trust) is the trailing
     * [INSPECTOR] — the conversation narrows in place, nothing dimmed (it replaced A2's centred dialog) — and so is the where
     * sheet off the composer chip (A2's popover); settings take the window as two [COLUMNS] (categories | page). A
     * [POPOVER] is for small pickers only: browse models ([presentationB]) and attach.
     */
    enum class Presentation { NONE, SHEET, POPOVER, SIDEBAR, INSPECTOR, COLUMNS }

    /** The settings stack: the root and every page reached from it (the places pages included). */
    fun isSettingsPage(r: Route?): Boolean = when (r) {
        Route.Settings, Route.Appearance, Route.ChatsSettings, Route.SystemPrompt, Route.Search, Route.Credits, Route.PlacesHub, Route.CloudKeyPicker, Route.AddKeys -> true
        else -> false
    }

    /**
     * [firstRunPush]: the key form's provider picker pushed from the where sheet's first run (not from settings), which
     * is sheet A of its own: a sheet, as before. A key form is a page of whatever opened it, so [sheetA] is its opener's
     * page ([FormOpener.surface]): the inspector's column, the settings' page column, or a sheet of its own over the chat.
     */
    fun presentation(sheetA: Route?, sheetB: Route?, expanded: Boolean, firstRunPush: Boolean = false): Presentation = when {
        sheetA == null -> Presentation.NONE
        !expanded -> Presentation.SHEET
        sheetA == Route.Threads -> Presentation.SIDEBAR
        // #35 V2 (2026-12-19, matching the approved stills and iOS): where (A2's popover) and trust (A2's dialog) share the
        // trailing inspector; the column swaps its content when the other opens. Browse models is a popover ([presentationB]).
        sheetA == Route.Where || sheetA == Route.ReasoningLevels || sheetA == Route.Trust -> Presentation.INSPECTOR
        (sheetA == Route.CloudKeyPicker || sheetA == Route.AddKeys) && firstRunPush -> Presentation.SHEET
        isSettingsPage(sheetA) -> Presentation.COLUMNS
        else -> Presentation.SHEET
    }

    /**
     * How sheet B (over sheet A) presents: today's sheet, except "browse models" at expanded width, a small picker, which is
     * the popover off the chip (#35 V2: popovers are for small pickers only — browse models and attach).
     */
    fun presentationB(sheetB: Route?, expanded: Boolean): Presentation = when {
        sheetB == null -> Presentation.NONE
        expanded && sheetB is Route.Browse -> Presentation.POPOVER
        else -> Presentation.SHEET
    }

    /** The inspector beside the list would leave the chat under this: the sidebar folds while the inspector is open. */
    val INSPECTOR_MIN_CHAT: Dp = 400.dp

    /**
     * Opening the inspector folds the sidebar when the chat would fall under [INSPECTOR_MIN_CHAT] (on the Duo, 951 − 375 −
     * 390 = 186 dp). A presentation fold, not the saved [SidebarFold]: closing the inspector brings the list back as it was.
     */
    fun inspectorFoldsSidebar(windowWidthDp: Float, hinge: Hinge?): Boolean {
        val s = split(windowWidthDp, hinge)
        return windowWidthDp.dp - s.list - s.spacer - UnfoldedLayout.INSPECTOR < INSPECTOR_MIN_CHAT
    }

    /** The inspector is not modal: the keyboard stays (and can come up) while it is open. Every sheet takes it down. */
    fun keepsFocus(p: Presentation): Boolean = p == Presentation.INSPECTOR

    /**
     * Whether the chat is scenery (hidden from accessibility) under sheet A's presentation: under a sheet or two-column
     * settings yes; beside the popover or the inspector no — it is still in use.
     */
    fun chatIsScenery(p: Presentation): Boolean = when (p) {
        Presentation.NONE, Presentation.POPOVER, Presentation.INSPECTOR -> false
        else -> true
    }

    /** The settings list's row for a page (its category); the root itself shows its first category's page. */
    fun settingsCategory(page: Route?): String? = when (page) {
        Route.Settings, Route.Appearance -> "appearance"
        Route.ChatsSettings, Route.SystemPrompt, Route.NearImport -> "chats"
        Route.Search -> "search"
        Route.PlacesHub, Route.CloudKeyPicker, Route.AddKeys -> "places & keys"
        Route.Credits -> "credits"
        else -> null
    }

    /** The page column's route: the root shows appearance (its first category), as iPadOS settings show their first. */
    fun settingsPage(sheetA: Route?): Route? = if (sheetA == Route.Settings) Route.Appearance else sheetA

    /** A page the list opens directly: the list is its way back, so it draws no "‹" at regular width. */
    fun settingsColumnRoot(page: Route?): Boolean = when (page) {
        Route.Appearance, Route.ChatsSettings, Route.Search, Route.Credits, Route.PlacesHub -> true
        else -> false
    }

    /**
     * Whether the root's back handler takes back. Below expanded width: today's rule (`route != null && route != Threads`).
     * At expanded width the chat is the root of a split, and back from it is the activity's: it never reopens a folded
     * list (pm 2026-12-15), and with the list shown there is nothing to go back to.
     */
    fun backEnabled(route: Route?, expanded: Boolean): Boolean = route != null && route != Route.Threads && !(expanded && route is Route.Chat)

    /** The chat's back (its ≡, the back gesture) opens the chats list: on a phone only. */
    fun chatBackOpensList(expanded: Boolean): Boolean = !expanded
}

/**
 * The column while the pane slides (the list or the inspector coming or going): from the width it had to the width it will have, in step with
 * the pane. [DuoLayout.columnWidth] itself steps down where the pane passes [DuoLayout.COLUMN_WHOLE_TO], so read frame by frame it would
 * narrow in the middle of a slide that widens the chat, and wrap the text twice.
 */
internal class ColumnSlide {
    private var fromPane = 0.dp
    private var fromColumn = 0.dp
    private var target: Dp? = null
    private var lastPane = 0.dp
    private var lastColumn = 0.dp

    /** The column in a pane [pane] wide now, on its way to [to]. */
    fun column(pane: Dp, to: Dp): Dp {
        if (target != to) {
            val first = target == null
            fromPane = if (first) to else lastPane; fromColumn = if (first) DuoLayout.columnWidth(to) else lastColumn
            target = to
        }
        val end = DuoLayout.columnWidth(to)
        val way = (to - fromPane).value
        val part = if (kotlin.math.abs(way) < 0.5f) 1f else ((pane - fromPane).value / way).coerceIn(0f, 1f)
        val width = (fromColumn + (end - fromColumn) * part).coerceAtMost((pane - DuoLayout.COLUMN_EDGE * 2).coerceAtLeast(0.dp))
        lastPane = pane; lastColumn = width
        return width
    }
}

/**
 * The selected sidebar row's look (pm call 4, revised the same day for every theme): the theme's accent as a solid fill
 * with WHITE title and meta text only where white on that accent reads at 4.5:1 or better. Where it doesn't (dark orange
 * #FF7A1A is 2.9:1; most dark accents and several themes' accents are light), the row is the accent at 18 % over the
 * sidebar's ground with the theme's normal ink, and a 3 dp accent bar at its leading edge carries the selection.
 * SidebarSelectionContrastTest reads the drawn row for every theme in light and dark; SidebarSelectionFillTest holds the rule.
 */
internal object SidebarSelection {
    const val MIN_CONTRAST = 4.5
    const val WASH_ALPHA = 0.18f
    val BAR_WIDTH: Dp = 3.dp
    val white: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.White

    /** [bar] null: the solid accent. Otherwise the wash, with the accent bar at the leading edge. */
    data class Look(val fill: androidx.compose.ui.graphics.Color, val title: androidx.compose.ui.graphics.Color,
                    val meta: androidx.compose.ui.graphics.Color, val bar: androidx.compose.ui.graphics.Color?) {
        val solid: Boolean get() = bar == null
    }

    fun contrast(a: androidx.compose.ui.graphics.Color, b: androidx.compose.ui.graphics.Color): Double {
        val la = a.luminance() + 0.05; val lb = b.luminance() + 0.05
        return maxOf(la, lb) / minOf(la, lb)
    }

    /** Whether white reads on the accent: the solid look. */
    fun solid(palette: TeemoonPalette): Boolean = contrast(white, palette.tint.copy(alpha = 1f)) >= MIN_CONTRAST

    fun of(palette: TeemoonPalette): Look {
        val accent = palette.tint.copy(alpha = 1f)
        return if (solid(palette)) Look(fill = accent, title = white, meta = white, bar = null)
        else Look(fill = accent.copy(alpha = WASH_ALPHA), title = palette.label, meta = palette.secondaryLabel, bar = accent)
    }

    /** The wash as drawn: the fill composited over the sidebar's ground. */
    fun drawnFill(palette: TeemoonPalette): androidx.compose.ui.graphics.Color =
        of(palette).fill.compositeOver(palette.groupedBackground)
}

/**
 * The sidebar's fold: OUR state, not the scaffold's. ListDetailPaneScaffold at expanded width shows list and detail side by
 * side and has no hide-the-list control, so this drives a single-pane directive (A2 README: "the sidebar toggle fights
 * the scaffold most"). Saved with [saver] through rememberSaveable: it survives rotation and process death. Back never
 * touches it.
 */
internal class SidebarFold(folded: Boolean = false) {
    var folded by mutableStateOf(folded)
        private set
    fun toggle() { folded = !folded }
    /** A way to the list from elsewhere (the incident sheet's "show chats", the expert row) unfolds it. */
    fun show() { folded = false }
    companion object {
        val saver: Saver<SidebarFold, Boolean> = Saver(save = { it.folded }, restore = { SidebarFold(it) })
    }
}
