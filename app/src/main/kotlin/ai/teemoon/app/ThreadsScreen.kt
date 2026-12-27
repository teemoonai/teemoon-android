// ports: teemoon/Views/Chat/ChatsListView.swift (iOS v1.3.0; the qualifier's link and result block, via ChatFilterQualifier) and (themed as settings (iOS v1.3.0)) — REBUILD in Compose (the list, search with the 150 ms debounce and the
//        docs/CHAT_TITLES.md (iOS, not in its public tree; ANDROID LEADS, the maintainer's pick via pm 2026-11-30: a long-press on a row opens rename / delete; search by the title the row shows)
//        remembered query, the index-unavailable fallback, the delete confirmation, swipe-to-delete, the deep link on open; no store review prompt)
package ai.teemoon.app

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId

import ai.teemoon.chat.ThreadEntity
import ai.teemoon.chat.ThreadFirstUser
import ai.teemoon.chat.ThreadListTitle
import ai.teemoon.chat.search.ChatSearchHighlight
import ai.teemoon.chat.search.ChatSearchResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.semantics.selected
import kotlinx.coroutines.delay

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ThreadsScreen(
    threads: List<ThreadEntity>,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
    /** The xmark: back to the chat this sheet covers. */
    onClose: () -> Unit,
    hapticsEnabled: Boolean = false,
    /** Ranked hits, or null when the index cannot answer — then the content scan below stands in. */
    onSearch: suspend (String) -> List<ChatSearchResult>? = { null },
    /** The no-index fallback: thread ids whose messages contain the text. */
    onFallbackSearch: suspend (String) -> Set<String> = { emptySet() },
    onDelete: (String) -> Unit = {},
    /** A delete failed and its row is back (ChatDeletion.failed): an alert says so until [onDismissDeleteFailure]. */
    deleteFailed: Boolean = false,
    onDismissDeleteFailure: () -> Unit = {},
    /** The list row's preview line, by thread. */
    previews: Map<String, String> = emptyMap(),
    /** Each thread's first user text, for the row's title (ThreadListTitle, kit rowtitle); a thread missing here has no user message. */
    firstUsers: Map<String, ThreadFirstUser> = emptyMap(),
    /** The search box survives leaving the list (ChatListSearchMemory). */
    initialQuery: String = "",
    /**
     * The restored query's answer, when the caller already holds it: drawn on the first frame instead of after
     * [onSearch] returns. Only a screenshot test passes it (the app passes null, and a restored query answers through
     * [onSearch] at once, undebounced): the answer lands in an effect and is drawn by the composition after it, which
     * Paparazzi does not always run — in a full verify the frame was the first composition, all five chats unfiltered;
     * alone it was the settled list (DesignSnapshotTest.chatsList_searchMatchesATitle, 2026-11-19).
     */
    initialHits: List<ChatSearchResult>? = null,
    onQueryChanged: (String) -> Unit = {},
    /** ChatListSearchMemory.freshOpens: a change opens the list clean — no search, scrolled to the top. */
    freshOpen: Int = 0,
    /** Opening a search hit: the hit rides along so the transcript can land on it. */
    onOpenHit: (String, ChatSearchResult) -> Unit = { id, _ -> onOpen(id) },
    nowMs: () -> Long = { System.currentTimeMillis() },
    /** 4A: the exposure filter's state (which chats are marked, whether the chips show); NONE draws the list as before. */
    exposure: ai.teemoon.chat.ExposureFilter.State = ai.teemoon.chat.ExposureFilter.State.NONE,
    /** Q1: opened from the expert view's incidents row, already filtered. */
    initialFiltering: Boolean = false,
    /** The list's filters (ChatFilter): "may have been exposed" is the first and, for now, the only one. */
    filters: List<ai.teemoon.chat.ChatFilter> = listOf(exposure.chatFilter()),
    /** The filter the list opens on, by id; none is the whole list. An id not in [filters] is none. */
    initialFilter: String? = if (initialFiltering) ai.teemoon.chat.ExposureFilter.CHAT_FILTER_ID else null,
    /** "delete these chats", after its confirm: never a default, never automatic. */
    onDeleteMany: (Set<String>) -> Unit = {},
    /**
     * A chat's rename: (id, the name or null when cleared), written with the source manual (CHAT_TITLES.md). When set, a long-press
     * opens the row menu (rename · delete) in place of going straight to delete's confirm; the swipe still deletes, and the confirm
     * stays behind "delete" (the maintainer's pick, via pm, 2026-11-30).
     */
    onRename: ((String, String?) -> Unit)? = null,
    /**
     * #35 (A2): the list as the expanded-width SIDEBAR rather than the sheet — "chats" with the compose button (and the filter
     * button) in its header, search at the top, plain rows under the date groups, [selectedId]'s row washed at 20 % tint. No X:
     * the list is folded by the chat's toggle, never closed. False (every phone) draws the sheet exactly as before.
     */
    sidebar: Boolean = false,
    selectedId: String? = null,
) {
    var query by remember(freshOpen) { mutableStateOf(initialQuery) }
    var activeId by remember(initialFilter) { mutableStateOf(initialFilter) }
    // B (the maintainer's pick, "i like B", 2026-12-01 in pm): a filter button in the top bar, its menu, the active filter as a token in search
    val bar = ChatFilterBar(filters, activeId)
    var filterMenu by remember { mutableStateOf(false) }
    // an active filter that left the list resets the list to none (ChatFilters.resolve)
    val activeFilter = bar.active
    LaunchedEffect(activeFilter == null) { if (activeFilter == null) activeId = null }
    var confirmDeleteMany by remember { mutableStateOf(false) }
    val listState = remember(freshOpen) { androidx.compose.foundation.lazy.LazyListState() }
    val seeded = screenshotSeam(initialHits)?.takeIf { initialQuery.isNotBlank() }   // null in a release build (1.1.1 audit B19)
    var hits by remember { mutableStateOf(seeded) }
    var hitsQuery by remember { mutableStateOf(if (seeded != null) initialQuery else "") }
    var indexUnavailable by remember { mutableStateOf(false) }
    var fallbackIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingDeletion by remember { mutableStateOf<ThreadEntity?>(null) }
    var menuFor by remember { mutableStateOf<ThreadEntity?>(null) }
    var renaming by remember { mutableStateOf<ThreadEntity?>(null) }
    LaunchedEffect(query) {
        onQueryChanged(query)
        if (query.isBlank()) { hits = null; indexUnavailable = false; hitsQuery = ""; return@LaunchedEffect }
        if (query == initialQuery && seeded != null) { hits = seeded; indexUnavailable = false; hitsQuery = query; return@LaunchedEffect }
        if (query != initialQuery) delay(150)   // fresh keystrokes debounce; a restored query answers at once
        val answer = onSearch(query)
        hits = answer; indexUnavailable = answer == null; hitsQuery = query
        if (answer == null) fallbackIds = onFallbackSearch(query)
    }
    val titles = threads.associate { it.id to ThreadListTitle.text(it.title, firstUsers[it.id]) }
    // searched by the title the row shows (see ChatListTitleSearch.searchTitle): a never-renamed chat has none stored since 1.2.0
    val titleOf = { t: ThreadEntity -> ChatListTitleSearch.searchTitle(t.title, firstUsers[t.id]) }
    // NO INDEX MEANS NO SEARCH, NOT AN EMPTY SEARCH: a null answer falls back to a content scan, never to "no matches".
    // 4A: the active filter narrows the list (the exposure filter: to the marked chats), and search works inside it
    val base = ai.teemoon.chat.ChatFilters.apply(threads, activeFilter)
    val shown: List<ThreadEntity> = when {
        query.isBlank() -> base
        // titles match too (chat-search-titles): the index holds message text only, and an imported chat's title is in none of it
        hits != null -> ChatListTitleSearch.shown(base, query, hits!!, titleOf)
        indexUnavailable -> ChatListTitleSearch.fallbackShown(base, query, fallbackIds, titleOf)
        else -> base   // awaiting the index's first answer — never scan here
    }
    fun snippet(t: ThreadEntity): String? = if (hitsQuery == query) hits?.firstOrNull { it.threadID == t.id }?.snippet else null
    val sections = ChatListBuckets.sections(shown, searching = query.isNotBlank(), nowMs = nowMs())

    // ChatsListView: xmark / "chats" / plus, date-bucketed inset groups, the search pill at the foot. A sheet over the chat, as on iOS.
    // the list scrolls UNDER the header's band and the search pill's (SheetHeaderBand; the maintainer 2026-12-09, his chats
    // sheet scrolled on both phones): it was cut at the bar's edge and again above the pill
    val listUnderHeader by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val listUnderPill by remember(listState) { derivedStateOf { listState.canScrollForward } }
    val density = androidx.compose.ui.platform.LocalDensity.current
    var pillHeight by remember { mutableStateOf(60.dp) }
    val ground = TeemoonColors.groupedBackground
    // #35 sidebar tone (2026-12-20): the sidebar draws on its own pane tone, one step off the chat's ground (PaneTone)
    if (sidebar) androidx.compose.runtime.CompositionLocalProvider(LocalTeemoonPalette provides TeemoonColors.palette.pane()) { val paneGround = TeemoonColors.groupedBackground
    Column(Modifier.fillMaxSize().background(paneGround).statusBarsPadding().navigationBarsPadding().semantics { testTagsAsResourceId = true }.testTag("sidebar")) {
        // #35 polish (pm's calls, 2026-12-18): the header is the top band's sidebar half — DuoLayout.BAR tall, every item
        // centred on the band's line (the chat bar beside it is the same height, so the line runs across both panes;
        // DuoBandAlignmentTest). The toggle sits at the band's leading edge (call 6), then the title, the filter button
        // (when a filter is offered) and compose (A2 README 6: square.and.pencil, not a +).
        val toggle = LocalSidebarToggle.current
        Row(Modifier.fillMaxWidth().height(DuoLayout.BAR).padding(horizontal = PanelHeaderLayout.SIDE).testTag("sidebar.header"), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ChatFilterLayout.BUTTON_GAP)) {
            if (toggle != null) CircleButton(toggle.glyph, toggle.label, toggle.onToggle, Modifier.testTag("sidebar.toggle"))
            Text("chats", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = TeemoonColors.label, maxLines = 1,
                modifier = Modifier.weight(1f).padding(start = if (toggle != null) PanelHeaderLayout.TITLE_GAP else 12.dp).testTag("sidebar.title"))
            if (bar.buttonShown) Box {
                ChatFilterButton(bar.buttonTinted, onClick = { filterMenu = true })
                androidx.compose.material3.DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }, shape = themeCorners(14.dp),
                    containerColor = TeemoonColors.secondaryBackground, modifier = Modifier.testTag("threads.filterMenu")) {
                    ChatFilterMenuRows(bar.menu) { id -> activeId = id; filterMenu = false }
                }
            }
            CircleButton(SidebarGlyphs.compose, SidebarGlyphs.NEW_CHAT, onNew, Modifier.testTag("sidebar.compose"))
        }
        bar.qualifier?.let { ChatFilterQualifier(it, bar.link, result = bar.emptyResult(threads), onClear = { activeId = null }) }
        if (threads.isEmpty()) { if (!(activeFilter != null && query.isBlank())) EmptyChatsState(Modifier.padding(top = 96.dp)) }
        else if (query.isNotBlank() && shown.isEmpty()) Text("no results", style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.secondaryLabel, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 48.dp))
        val selection = SidebarSelection.of(TeemoonColors.palette)
        // one leading edge for the rows' text, the selected row's and the headers' (call 4): the inset, then the row's padding
        val textEdge = DuoLayout.SELECTION_INSET + DuoLayout.ROW_PADDING
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("threads.list"), state = listState, contentPadding = PaddingValues(bottom = 8.dp)) {
            sections.forEach { section ->
                item(key = "h-" + section.title) {
                    // call 7: one header style on both platforms, bold sans — never the theme's label face (Lift's is a
                    // letter-spaced monospace), so the system sans at the body size, bold, tracking 0
                    Text(section.title, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif, letterSpacing = 0.sp),
                        fontWeight = FontWeight.Bold, color = TeemoonColors.secondaryLabel,
                        modifier = Modifier.padding(start = textEdge, top = 16.dp, bottom = 4.dp).testTag("sidebar.sectionHeader"))
                }
                itemsIndexed(section.threads, key = { _, t -> t.id }) { _, t ->
                    val bucket = DateBucket.of(t.timestamp, nowMs())
                    val hit = if (hitsQuery == query) hits?.firstOrNull { it.threadID == t.id } else null
                    val on = t.id == selectedId
                    val haptic = LocalHapticFeedback.current
                    // the open chat (call 4): 20 dp in from each side — the accent with white text where white reads at 4.5:1 on
                    // it, else the accent at 18 % with the normal ink and a 3 dp accent bar at the leading edge (SidebarSelection)
                    val ink = if (on) selection.title else TeemoonColors.label
                    val meta = if (on) selection.meta else TeemoonColors.secondaryLabel
                    Box(Modifier.padding(horizontal = DuoLayout.SELECTION_INSET).fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(SidebarLayout.ROW_RADIUS))
                        .then(if (on) Modifier.drawBehind {
                            drawRect(selection.fill)
                            selection.bar?.let { bar -> val w = SidebarSelection.BAR_WIDTH.toPx()
                                // the LEADING edge: the right one under a right-to-left layout
                                val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) size.width - w else 0f
                                drawRect(bar, topLeft = androidx.compose.ui.geometry.Offset(x, 0f), size = androidx.compose.ui.geometry.Size(w, size.height)) }
                        } else Modifier)
                        .combinedClickable(onClick = { if (hit != null) onOpenHit(t.id, hit) else onOpen(t.id) }, onLongClick = { if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.LongPress); if (onRename != null) menuFor = t else pendingDeletion = t })
                        .semantics { selected = on }.testTag(if (on) "sidebar.row.selected" else "sidebar.row")) {
                        if (onRename != null) RowsMenu(menuFor?.id == t.id, { menuFor = null }, chatRowMenu(onRename = { renaming = t }, onDelete = { pendingDeletion = t }), tag = "threads.rowMenu")
                        Column(Modifier.padding(horizontal = DuoLayout.ROW_PADDING, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val markedTitle = if (query.isBlank()) null else ChatListTitleSearch.highlightedTitle(titleOf(t), query)
                                Text(markedTitle?.let { highlighted(it, if (on && selection.solid) ink else SearchMatch.color(TeemoonColors.palette)) } ?: AnnotatedString(titles[t.id] ?: ThreadListTitle.UNTITLED), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).testTag("sidebar.rowTitle"))
                                Text(ChatListBuckets.compactTime(t.timestamp, bucket), style = MaterialTheme.typography.bodySmall, color = meta)
                            }
                            val sn = snippet(t)
                            if (sn != null) Text(highlighted(ChatSearchHighlight.centred(sn), if (on && selection.solid) ink else SearchMatch.color(TeemoonColors.palette)), style = MaterialTheme.typography.bodyMedium, color = meta, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            else previews[t.id]?.takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = meta, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            if (activeFilter?.id != ai.teemoon.chat.ExposureFilter.CHAT_FILTER_ID && exposure.badge(t.id, filtering = false)) ExposureCapsule()
                        }
                    }
                }
            }
            if (bar.deleteOffered) item(key = "deleteExposed") { DeleteTheseRow(onClick = { confirmDeleteMany = true }) }
        }
        // search at the FOOT of the sidebar (call 5: one placement on both platforms; iOS .searchable(placement: .sidebar)
        // puts it there, Messages too): a slim field in the row inset — 32 dp drawn, the 48 dp row its touch target — the
        // list above it is the result, and an active filter is its token, as in the sheet's search pill
        // the list ends ABOVE the field (pm 2026-12-18: "earlier" was cut in half at the field's top edge): while more of it
        // lies below, the foot's band draws the ground under the field, over the list's last SidebarLayout.FOOT_SOLID, and a
        // SheetHeaderBand.FADE fade above that, so nothing is cut by the edge — the phone sheet's search band (sheetFooterBand)
        SidebarSearchField(query, { query = it }, token = bar.token?.let { f -> { ChatFilterToken(f, onClear = { activeId = null }, modifier = Modifier.weight(3f, fill = false)) } },
            modifier = Modifier.testTag("sidebar.foot").sheetFooterBand(paneGround, SidebarLayout.FOOT_SOLID) { listUnderPill }.padding(horizontal = DuoLayout.SELECTION_INSET))
    } } else
    GroupedPage(scroll = false) {
      SheetHeaderScaffold(header = {
        NavBar(title = "chats",
            // chrome is ink (chromeTint; pm 2026-11-29, pick 1), where iOS's ChatsListView tints its xmark and plus
            leading = { CircleButton(Icons.Filled.Close, "close", onClose) },
            trailing = {
                if (!bar.buttonShown) CircleButton(Icons.Filled.Add, "new chat", onNew)
                else Row(horizontalArrangement = Arrangement.spacedBy(ChatFilterLayout.BUTTON_GAP)) {
                    Box {
                        ChatFilterButton(bar.buttonTinted, onClick = { filterMenu = true })
                        // as the row menu; sized to its rows, so no label is cut at the largest text
                        androidx.compose.material3.DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }, shape = themeCorners(14.dp),
                            containerColor = TeemoonColors.secondaryBackground, modifier = Modifier.testTag("threads.filterMenu")) {
                            ChatFilterMenuRows(bar.menu) { id -> activeId = id; filterMenu = false }
                        }
                    }
                    CircleButton(Icons.Filled.Add, "new chat", onNew)
                }
            })
      }, scrolled = { listUnderHeader }, modifier = Modifier.weight(1f).fillMaxWidth()) { top ->
      Box(Modifier.fillMaxSize()) {
      Column(Modifier.fillMaxSize()) {
        val lead = bar.qualifier != null || threads.isEmpty() || (query.isNotBlank() && shown.isEmpty())
        if (lead) Spacer(Modifier.height(top))

        // the active filter's approved qualifier and link (its qualified empty state at 0) at the top of the list; kept nothing, they are the result
        bar.qualifier?.let { ChatFilterQualifier(it, bar.link, result = bar.emptyResult(threads), onClear = { activeId = null }) }

        // iOS: with a filter on and no search, the qualifier is the answer, so no placeholder under it ("no chats yet" / "no results" overclaim)
        if (threads.isEmpty()) { if (!(activeFilter != null && query.isBlank())) EmptyChatsState(Modifier.padding(top = 120.dp)) }
        else if (query.isNotBlank() && shown.isEmpty()) Text("no results", style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.secondaryLabel, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 48.dp))

        LazyColumn(Modifier.weight(1f).fillMaxWidth().semantics { testTagsAsResourceId = true }.testTag("threads.list"), state = listState, contentPadding = PaddingValues(top = if (lead) 0.dp else top, bottom = 16.dp + pillHeight)) {
            sections.forEachIndexed { sectionIndex, section ->
                item(key = "h-" + section.title) { SectionLabel(section.title, first = sectionIndex == 0 && !lead) }   // settings' header style (iOS listSectionHeader, 61746cb7): lowercase, never an uppercase label of its own
                itemsIndexed(section.threads, key = { _, t -> t.id }) { i, t ->
                    val bucket = DateBucket.of(t.timestamp, nowMs())
                    val hit = if (hitsQuery == query) hits?.firstOrNull { it.threadID == t.id } else null
                    val first = i == 0; val last = i == section.threads.lastIndex
                    val r = ChatListCard.RADIUS
                    // the row's share of the card: Android's native circular corner, not ContinuousCornerShape: HWUI has a fast path only for rect and circular round-rect clips, shapes and shadows; a continuous Path cost ~4-5 ms of COMMAND_ISSUE a frame in scrolling sheets and lists (the planning notes). The maintainer 2026-12-09: "Lets just use Androids native primatives for the corners that are causibf slowdown" (docs/ANDROID_NATIVE.md)
                    val shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = if (first) r else 0.dp, topEnd = if (first) r else 0.dp, bottomEnd = if (last) r else 0.dp, bottomStart = if (last) r else 0.dp)
                    // Swipe from the trailing edge to delete (the iOS swipe action, and Android's own gesture); long-press does the same.
                    val haptic = LocalHapticFeedback.current
                    // light (Lift): the rows are one floating card, as the settings groups are — its shadow and hairline on the outer edges
                    // the theme's outline round the card (ThemeShape.outlineWidth: the cute themes), drawn per row as one card
                    TrailingSwipe("delete", { pendingDeletion = t }, modifier = Modifier.padding(horizontal = 16.dp).liftCardSegment(LocalLightStyle.current?.let { ls -> ls.copy(cardRadius = r) }, first, last).clip(shape).themeOutlineSegment(r, first, last)) {
                    Column(Modifier.fillMaxWidth().background(TeemoonColors.groupedCard)
                        .combinedClickable(onClick = { if (hit != null) onOpenHit(t.id, hit) else onOpen(t.id) }, onLongClick = { if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.LongPress); if (onRename != null) menuFor = t else pendingDeletion = t })) {
                        if (onRename != null) RowsMenu(menuFor?.id == t.id, { menuFor = null }, chatRowMenu(onRename = { renaming = t }, onDelete = { pendingDeletion = t }), tag = "threads.rowMenu")
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                // a title match is marked as the reason the row is here, as a snippet's terms are
                                // themed as settings (the maintainer 2026-12-06, "the chat list looks half themed"; iOS): the title in the
                                // theme's body font at a settings label's weight (regular; a match still shows bold), date and preview in the body
                                // font and ink2 (the date was Lift's mono key in light)
                                val markedTitle = if (query.isBlank()) null else ChatListTitleSearch.highlightedTitle(titleOf(t), query)
                                Text(markedTitle?.let { highlighted(it, SearchMatch.color(TeemoonColors.palette)) } ?: AnnotatedString(titles[t.id] ?: ThreadListTitle.UNTITLED), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(ChatListBuckets.compactTime(t.timestamp, bucket), style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
                            }
                            val sn = snippet(t)
                            if (sn != null) Text(highlighted(ChatSearchHighlight.centred(sn), SearchMatch.color(TeemoonColors.palette)), style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.secondaryLabel, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            else Text(previews[t.id]?.takeIf { it.isNotEmpty() } ?: " ", style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.secondaryLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            // 4A: the orange capsule on each marked chat while the warning runs (Q1: gone after it); filtered, every row is one
                            if (activeFilter?.id != ai.teemoon.chat.ExposureFilter.CHAT_FILTER_ID && exposure.badge(t.id, filtering = false)) ExposureCapsule()
                        }
                        if (!last) InsetDivider(modifier = Modifier.testTag("threads.rowDivider"))
                    }
                    }
                }
            }
            // 4A: deleting the marked chats is a separate, deliberate action, offered only while filtered, behind a confirm; on iOS
            // a Section of its own at the list's end, so it scrolls with the list
            if (bar.deleteOffered) item(key = "deleteExposed") { DeleteTheseRow(onClick = { confirmDeleteMany = true }) }
        }
      }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().testTag("sheet.footerBand").onSizeChanged { pillHeight = with(density) { it.height.toDp() } }.sheetFooterBand(ground) { listUnderPill }) {
        SearchPill(query, { query = it }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            // the token takes up to three quarters of the field, the typed text the rest; at the largest text its label is cut there
            token = bar.token?.let { f -> { ChatFilterToken(f, onClear = { activeId = null }, modifier = Modifier.weight(3f, fill = false)) } })
        }
      }
      }
    }
    if (confirmDeleteMany && activeFilter != null) {
        val ids = ai.teemoon.chat.ChatFilters.apply(threads, activeFilter).map { it.id }.toSet()
        AlertFor(ThreadsAlerts.deleteMany(ids.size, onDelete = { confirmDeleteMany = false; activeId = null; onDeleteMany(ids) }, onCancel = { confirmDeleteMany = false }))
    }
    renaming?.let { t -> onRename?.let { save ->
        RenameSheet(visible = true, state = remember(t.id) { RenameState(renameInitial(t.title, firstUsers[t.id])) }, onDismiss = { renaming = null }, onSave = { saved -> save(t.id, saved.title) }) } }
    pendingDeletion?.let { t ->
        AlertFor(ThreadsAlerts.deleteChat(onDelete = { onDelete(t.id); pendingDeletion = null }, onCancel = { pendingDeletion = null }))
    }
    if (deleteFailed) AlertFor(ThreadsAlerts.deleteFailed(onDismissDeleteFailure))
}

/**
 * The color of a search match in the chat list: the primary label, so the matched words stand out in bold from the
 * secondary snippet around them without the accent (the maintainer 2026-11-12, "yes to the search match change"; it was
 * the tint, chat-search-titles-highlight 2026-11-06).
 */
/**
 * The chats list's card corner. iOS draws the list `.insetGrouped` (PosterViews.swift PosterListStyle, iOS), so
 * its card is the system's: 26 pt on iOS 26, read r45 26.00 pt off the chats list's card in a native 3x still
 * (ElementCornerProfileTest's card edge, the planning notes). Android drew 20 dp until
 * 2026-12-09 (pm's go under the maintainer's match-iOS direction: 20 -> 26). Light too (the maintainer 2026-12-09: "26, like iOS today"): Lift's
 * 14 no longer applies here.
 */
object ChatListCard {
    val RADIUS = 26.dp
}

/**
 * "delete these chats" as iOS draws it (the maintainer 2026-12-09: "iOS's red row in a group"; teemoon-ios 424e4640 ChatsListView.swift:271,
 * a `role: .destructive` Button, full width, in a Section of its own after the list): the red label centred in a row of its own
 * inset group (26, continuous), a section's gap under the last chats. It was an outlined 20 dp capsule under the list. The words,
 * the confirm it opens and what that deletes are as they were.
 */
@Composable
internal fun DeleteTheseRow(onClick: () -> Unit) {
    InsetGroup(Modifier.padding(top = 32.dp).testTag("threads.deleteExposedGroup")) {
        Box(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp).testTag("threads.deleteExposed"),
            contentAlignment = Alignment.Center) {
            Text(ai.teemoon.chat.ExposureFilterCopy.DELETE_THESE, style = MaterialTheme.typography.bodyLarge, color = DestructiveInk.of(TeemoonColors.palette), textAlign = TextAlign.Center)
        }
    }
}

/**
 * The red of a destructive row on a sheet's card (pm 2026-12-09): iOS's Increase-Contrast system red. The Pixel smoke on 32b9b10f
 * read the system red #FF453A at 4.09:1 on the dark sheet's card #2C2C2E (teemoon dark), under the 4.5:1 text floor. pm named
 * #FF6961 / #D70015 (UIColor.systemRed's accessibilityHighContrast before iOS 26); Apple's HIG colour table (2026-12-09) gives
 * Increased contrast red as R255 G97 B101 dark and R233 G21 B45 light, so those are used: #FF6165 reads 4.74:1 on #2C2C2E,
 * #E9152D 4.56:1 on white. Drawn by "delete these chats" (baf08937), then (pm 2026-12-09 "Yes") "delete all chats", "remove
 * key", "delete this setup" / "forget this computer", "stop" and the failed pull's "dismiss" (the same pair, 4.09). Only the
 * system red is replaced: a theme's own danger, already re-solved for its cards (4.51-5.65), stays, and the IC red would fall
 * under the floor there (#FF6165 on mochi's #4A3240, 3.9:1). Menus take it in dark only ([menu]); not alerts (their buttons sit on the ground, where the system red reads). DestructiveRedContrastTest holds
 * every destructive control, every theme, light and dark, with SmokeTourTest's measure.
 */
internal object DestructiveInk {
    /** UIKit's systemRed as the palettes carry it ([TeemoonPalette.dark] / [TeemoonPalette.light]). */
    val SYSTEM_DARK = androidx.compose.ui.graphics.Color(0xFFFF453A); val SYSTEM_LIGHT = androidx.compose.ui.graphics.Color(0xFFD70015)
    /** Apple HIG, systemRed, Increased contrast: dark R255 G97 B101, light R233 G21 B45. */
    val HIGH_CONTRAST_DARK = androidx.compose.ui.graphics.Color(0xFFFF6165); val HIGH_CONTRAST_LIGHT = androidx.compose.ui.graphics.Color(0xFFE9152D)
    fun of(p: TeemoonPalette): androidx.compose.ui.graphics.Color = when (p.red) {
        SYSTEM_DARK -> HIGH_CONTRAST_DARK
        SYSTEM_LIGHT -> HIGH_CONTRAST_LIGHT
        else -> p.red
    }
    /**
     * A context menu's "delete" (the chats list's long-press, the places row's): the IC red in dark only (the chats sheet's
     * menu #2C2C2E read the system red at 4.09); light keeps the palette's red, 4.35-4.48 on the menus' light fills, as iOS's
     * own menus draw it — Apple's IC light red reads lower there (3.8). pm 2026-12-09.
     */
    fun menu(p: TeemoonPalette): androidx.compose.ui.graphics.Color = if (p.dark) of(p) else p.red
}

/**
 * The chats list's two confirms, as data (AlertSpec). They were Material AlertDialogs (confirm trailing, dismiss leading;
 * stacked, Material puts the confirm on top); AlertFor stacks them in that stacked order, the delete above the cancel,
 * with the same labels, the same red delete, and an outside tap or back doing what cancel does (pm 2026-12-09, match iOS).
 */
internal object ThreadsAlerts {
    fun deleteMany(count: Int, onDelete: () -> Unit, onCancel: () -> Unit) = AlertSpec(
        ai.teemoon.chat.ExposureFilterCopy.deleteTitle(count), ai.teemoon.chat.ExposureFilterCopy.deleteMessage(count),
        listOf(ai.teemoon.chat.ExposureFilterCopy.DELETE to onDelete, ai.teemoon.chat.ExposureFilterCopy.CANCEL to onCancel),
        onDismiss = onCancel, destructive = setOf(ai.teemoon.chat.ExposureFilterCopy.DELETE))
    fun deleteFailed(onOk: () -> Unit) = AlertSpec(ChatDeletion.FAILED_TITLE, ChatDeletion.FAILED_MESSAGE, listOf("ok" to onOk), onDismiss = onOk)
    fun deleteChat(onDelete: () -> Unit, onCancel: () -> Unit) = AlertSpec("delete this chat?", "this conversation is removed from this device. it cannot be undone.",
        listOf("delete" to onDelete, "cancel" to onCancel), onDismiss = onCancel, destructive = setOf("delete"))
}

/** #35: the sidebar's measures — the header is the band (DuoLayout.BAR); a 10 dp row corner; the foot's search 32 dp in a 48 dp row. */
internal object SidebarLayout {
    val ROW_RADIUS = 10.dp
    val SEARCH_HEIGHT = 32.dp
    val SEARCH_ROW = 48.dp
    /** The opaque ground over the list's last 4 dp above the foot's field, under its fade (the list's edge cuts nothing seen). */
    val FOOT_SOLID = 4.dp
}

/** The sidebar's search, at its foot (#35 call 5): the sheet's search pill at the sidebar's scale. */
@Composable
private fun SidebarSearchField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, token: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null) {
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    Box(modifier.fillMaxWidth().heightIn(min = SidebarLayout.SEARCH_ROW).clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) { runCatching { focus.requestFocus() } },
        contentAlignment = Alignment.Center) {
        Row(Modifier.fillMaxWidth().heightIn(min = SidebarLayout.SEARCH_HEIGHT).clip(themeCorners(SidebarLayout.SEARCH_HEIGHT / 2)).background(TeemoonColors.fill)
            .padding(horizontal = 10.dp).testTag("sidebar.search"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.Search, null, tint = TeemoonColors.secondaryLabel, modifier = Modifier.size(16.dp))
            token?.invoke(this)
            val style = MaterialTheme.typography.bodyMedium.copy(color = TeemoonColors.label)
            androidx.compose.foundation.text.BasicTextField(value, onValueChange, modifier = Modifier.weight(1f).focusRequester(focus).testTag("sidebar.searchField"), textStyle = style, singleLine = true,
                cursorBrush = androidx.compose.ui.graphics.SolidColor(TeemoonColors.tint),
                decorationBox = { inner -> Box { if (value.isEmpty() && token == null) Text("search", style = style, color = TeemoonColors.secondaryLabel); inner() } })
        }
    }
}

object SearchMatch {
    fun color(palette: TeemoonPalette): androidx.compose.ui.graphics.Color = palette.label
}

/** The `attributed` half of ChatSearchHighlight: matched runs in bold, everything else inherited. */
/** A match is bold in [matchColor] ([SearchMatch.color]), in titles and message snippets alike. */
private fun highlighted(snippet: String, matchColor: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified) = buildAnnotatedString {
    for (seg in ChatSearchHighlight.segments(snippet)) {
        if (seg.isMatch) withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = matchColor)) { append(seg.text) } else append(seg.text)
    }
}
