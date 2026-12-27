// ports: teemoon/Chat/ChatFilter.swift (iOS v1.3.0; ChatFilterBar.link, emptyResult); teemoon/Views/Chat/ChatsListView.swift (iOS v1.3.0; ChatFilterQualifier: the link, the result block; iOS merge 4631e8f7)
// android leads (1.2.0 chat filter, the maintainer's pick B, "i like B", 2026-12-01 in pm; the variants at
// the planning notes): iOS ports this file and ChatFilterBarTest from the commit that adds it.
package ai.teemoon.app

import ai.teemoon.chat.ChatFilter
import ai.teemoon.chat.ChatFilters
import ai.teemoon.chat.ExposureFilter
import ai.teemoon.chat.ExposureFilterCopy
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The words the filter's controls add: TalkBack's names, drawn nowhere. Approved copy (ApprovedChatFilterLabels120Test); a change
 * here is a new go.
 */
object ChatFilterCopy {
    // approved: the maintainer 2026-12-01, in pm ("Yes, both as written"; the planning notes, WORDING GO 2026-12-01, both apps)
    /** The filter button's TalkBack name. */
    const val BUTTON = "filter chats"
    // approved: the maintainer 2026-12-01, in pm ("Yes, both as written"; the planning notes, WORDING GO 2026-12-01, both apps)
    /** The token's remove action, as TalkBack offers it. */
    const val CLEAR = "remove filter"
}

/**
 * What the chats list draws of its filters (B): a filter button in the top bar while any filter shows, tinted while one is
 * active; a menu of "all" then each shown filter with its count; the active filter as a removable token in the search field,
 * and its approved qualifier (the qualified empty state at 0) at the top of the list. Pure: the list's state holder.
 */
data class ChatFilterBar(val filters: List<ChatFilter>, val activeId: String?) {
    /** One menu row: [id] null is "all". */
    data class MenuItem(val id: String?, val label: String, val count: Int?, val checked: Boolean, val warn: Boolean)

    val active: ChatFilter? = ChatFilters.active(filters, activeId)
    val buttonShown: Boolean = ChatFilters.rowShown(filters, active?.id)
    val buttonTinted: Boolean = active != null
    val token: ChatFilter? get() = active
    val qualifier: String? get() = active?.qualifier
    /** Ends the qualifier, at any count (iOS ChatFilterBar.link (iOS v1.3.0)); none without a qualifier. */
    val link: ai.teemoon.chat.Link? get() = if (active?.qualifier == null) null else active.link
    /** The active filter keeps none of [threads]: its qualifier and link are the result, never "no results" (iOS emptyResult). */
    fun emptyResult(threads: List<ai.teemoon.chat.ThreadEntity>): Boolean = active?.qualifier != null && ChatFilters.apply(threads, active).isEmpty()
    val menu: List<MenuItem> = listOf(MenuItem(null, ExposureFilterCopy.ALL, null, checked = active == null, warn = false)) +
        ChatFilters.shown(filters, active?.id).map { MenuItem(it.id, it.label, it.count, checked = it.id == active?.id, warn = it.warn) }
    /** "delete these chats": while the active filter offers it and has a match; never a default, behind a confirm. */
    val deleteOffered: Boolean get() = active != null && active.offersDeleteAll && active.count > 0
}

/**
 * How the chats list is entered (Q1): the incident sheet's and the expert row's "show chats that may have been exposed" open it on
 * the exposure filter; any other way opens it on all. MainActivity holds one; leaving the list resets it.
 */
class ChatsListEntry {
    var initialFilter by mutableStateOf<String?>(null)
        private set
    /** Each way in counts, so the expanded-width sidebar (always on screen, #35) re-opens filtered on every one. */
    var opens by androidx.compose.runtime.mutableIntStateOf(0)
        private set
    fun showExposed() { initialFilter = ExposureFilter.CHAT_FILTER_ID; opens++ }
    fun left() { initialFilter = null }
}

/** The bar's measures: the button as the top bar's other circles, 8 from "+"; the token 28 tall; the menu's 48 rows. */
object ChatFilterLayout {
    val BUTTON = 44.dp
    val BUTTON_GAP = 8.dp
    val GLYPH = 22.dp
    val TOKEN_HEIGHT = 28.dp
    val MENU_ROW = 48.dp
    val MENU_MIN_WIDTH = 200.dp
    val QUALIFIER_SIDE = 16.dp
}

/** The filter button: the top bar's circle with a three-line filter glyph; the tint fill and tint ink while a filter is on. */
@Composable
fun ChatFilterButton(tinted: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val l = ChatFilterLayout
    val ink = if (tinted) TeemoonColors.tint else chromeTint()
    val fill = if (tinted) TeemoonColors.tintFill.copy(alpha = 0.18f) else chromeBackground()
    Box(modifier.size(l.BUTTON).floatingSurface(CircleShape, fill)
        .clickable(onClick = onClick).semantics { contentDescription = ChatFilterCopy.BUTTON; role = Role.Button; selected = tinted }
        .testTag("threads.filterButton"), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(l.GLYPH)) {
            val w = size.width; val s = 1.5.dp.toPx()
            for ((y, len) in listOf(0.28f to 0.86f, 0.5f to 0.58f, 0.72f to 0.3f))
                drawLine(ink, Offset(w * (1 - len) / 2, size.height * y), Offset(w * (1 + len) / 2, size.height * y), s, cap = StrokeCap.Round)
        }
    }
}

/** The menu's rows: "all", then each filter; a check on the active one, its count, the warning triangle. Sized to its content. */
@Composable
fun ChatFilterMenuRows(items: List<ChatFilterBar.MenuItem>, onSelect: (String?) -> Unit) {
    val l = ChatFilterLayout
    Column(Modifier.width(IntrinsicSize.Max).widthIn(min = l.MENU_MIN_WIDTH)) {
        for (it in items) Row(Modifier.fillMaxWidth().heightIn(min = l.MENU_ROW).clickable { onSelect(it.id) }.padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { selected = it.checked }.testTag("threads.filterMenu." + (it.id ?: "all")),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.width(18.dp)) { if (it.checked) Text("✓", style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.label, modifier = Modifier.clearAndSetSemantics {}) }
            // the label takes the row's room: the menu is as wide as its widest row, so it wraps only past the screen, never truncates
            Text(it.label, style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.label, modifier = Modifier.weight(1f))
            it.count?.let { n -> Text("$n", style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.secondaryLabel) }
            if (it.warn) TriangleGlyph(TeemoonColors.warningMark, 14.dp)
        }
    }
}

/** The menu drawn in place, for snapshots (a snapshot cannot draw a popup window): the popup's surface around the same rows. */
@Composable
fun ChatFilterMenuCard(items: List<ChatFilterBar.MenuItem>, modifier: Modifier = Modifier) {
    Box(modifier.shadow(12.dp, themeCorners(14.dp)).clip(themeCorners(14.dp)).background(TeemoonColors.secondaryBackground).padding(vertical = 8.dp)) {
        ChatFilterMenuRows(items) {}
    }
}

/**
 * The active filter in the search field: its warning triangle, its label, a ✕. The whole token is the remove control; TalkBack
 * reads the filter's label and offers [ChatFilterCopy.CLEAR] as the action.
 */
@Composable
fun ChatFilterToken(filter: ChatFilter, onClear: () -> Unit, modifier: Modifier = Modifier) {
    val l = ChatFilterLayout
    // 14 corners: a capsule on one line (28 tall), a rounded box when the label wraps at the largest text
    Row(modifier.clip(ContinuousCornerShape(14.dp)).background(TeemoonColors.tintFill.copy(alpha = 0.18f))
        .clickable(onClickLabel = ChatFilterCopy.CLEAR, role = Role.Button, onClick = onClear)
        .heightIn(min = l.TOKEN_HEIGHT).padding(start = 10.dp, end = 8.dp, top = 3.dp, bottom = 3.dp).testTag("threads.filterToken"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (filter.warn) TriangleGlyph(TeemoonColors.warningMark, 11.dp)
        // wraps rather than cuts at the largest text (the sweep's clipped check); two lines is the most a 3/4-wide token needs
        Text(filter.label, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium), color = TeemoonColors.label, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false))
        Text("✕", style = MaterialTheme.typography.labelMedium, color = TeemoonColors.secondaryLabel, modifier = Modifier.clearAndSetSemantics {})
    }
}

/**
 * The active filter's approved qualifier at the top of the list (16 from the sides, 4 above, 8 below), ended by its approved [link]
 * ("what happened", to the incident page: iOS). With nothing kept ([result]) the qualifier and the link are the result of
 * the filter, so they are drawn at body size in the primary ink, with room around them, never as a footnote.
 */
@Composable
fun ChatFilterQualifier(text: String, link: ai.teemoon.chat.Link? = null, result: Boolean = false, onClear: () -> Unit = {}) {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    Column(Modifier.fillMaxWidth().padding(start = ChatFilterLayout.QUALIFIER_SIDE, end = ChatFilterLayout.QUALIFIER_SIDE, top = 4.dp, bottom = 8.dp)
        .padding(vertical = if (result) 6.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(if (result) 8.dp else 4.dp)) {
        Text(text, style = if (result) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodySmall,
            color = if (result) TeemoonColors.label else TeemoonColors.secondaryLabel,
            // TalkBack: the qualifier offers the filter's removal as an action (iOS ChatsListView's accessibilityAction(named: removeFilter), 0770d3a8)
            modifier = Modifier.semantics { customActions = listOf(CustomAccessibilityAction(ChatFilterCopy.CLEAR) { onClear(); true }) }.testTag("threads.filterQualifier"))
        link?.let { l ->
            Text(l.label, style = (if (result) MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold) else MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium))
                .copy(textDecoration = LinkUnderline), color = TeemoonColors.link,
                modifier = Modifier.clickable(role = Role.Button) { runCatching { uri.openUri(l.url) } }.testTag("threads.filterLink"))
        }
    }
}
