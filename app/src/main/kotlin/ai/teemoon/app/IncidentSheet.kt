// android leads; iOS ports from this commit (1.1.2 incident warning, the maintainer's pick "B + lock tweak", 2026-11-27 in pm:
// the planning notes; strings :44). The layout is variant B's (throwaway/112-incident-variants 8ed2fbe2,
// IncidentVariants.kt, rendered in the planning notes).
//
// The near.ai incident warning in a chat, after the maintainer 2026-11-27 ("it takes up alot of precious real estate. theres no way to get
// rid of it"): no band under the title. The first time a near.ai chat opens (any model, sealed or plain) a half sheet says what
// happened, once per incident per device; "got it" or a swipe closes it for good. After that a CLOSED incident leaves the chat's
// lock as it would be without one; an OPEN incident keeps it orange. The trust sheet's card, the expert row, the capsules, the
// divider and the filter are unchanged. All of it ends with the everyday period (IncidentWarning.level: window.to + 30 days).
package ai.teemoon.app

import ai.teemoon.chat.IncidentExposureCopy
import ai.teemoon.confidential.IncidentNotice
import ai.teemoon.confidential.IncidentNoticeCopy
import ai.teemoon.confidential.IncidentSheetCopy
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Which incidents' sheets this device has shown and closed, across launches. A settings key with a default (unseen), never Room.
 * "got it", a swipe, a scrim tap and back all count as seen: the sheet is a one-time notice.
 *
 * SEEN IS OF THE RECORD AS IT WAS (audit on b253688a): the key is the page AND its status and window, so the same page reopened
 * (closed → open) or given a wider window is a new notice and its sheet shows again. Keys of an earlier shape are simply unused.
 */
class IncidentSheetSeen(private val prefs: Prefs) {
    private val _revision = MutableStateFlow(0)
    /** Bumped on every [markSeen]: the trust snapshot re-reads [isSeen] when it changes. */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    fun isSeen(n: IncidentNotice.Notice): Boolean = prefs.getBoolean(key(n)) == true

    fun markSeen(n: IncidentNotice.Notice) {
        if (isSeen(n)) return
        prefs.putBoolean(key(n), true)
        _revision.value += 1
    }

    companion object {
        const val KEY_PREFIX = "incidentSheetSeen."
        /** "incidentSheetSeen.<page>|<status>|<window.from>|<window.to or empty>": stable while the record doesn't change materially. */
        fun key(n: IncidentNotice.Notice) = KEY_PREFIX + listOf(n.page, n.incident.status, n.incident.window.from, n.incident.window.to ?: "").joinToString("|")
    }
}

/**
 * The sheet, as data (the trust snapshot carries it; no composable decides it). [incidents] are the chat's notices
 * (TrustSnapshot.incidents: a near.ai chat's); only the everyday ones count. EVERY everyday record is read, not the first (audit on
 * b253688a: IncidentNotice.shown sorts by level alone, and a seen closed record sorting first hid an open one's sheet). The incident
 * no longer colours the title lock or the hero (backlog #8, the maintainer 2026-12-12 via pm: "the hack notice is informational and shouldn't
 * change to orange"): lockOrange is gone, and the lock is the trust page hero's colour (TitleLockTint).
 */
object IncidentSheetRule {
    /** The sheet to show over this chat: the first everyday record this device hasn't seen, an open one before a closed one. */
    fun sheet(incidents: List<IncidentNotice.Notice>, seen: (IncidentNotice.Notice) -> Boolean): IncidentNotice.Notice? =
        incidents.filter { it.everyday && !seen(it) }.sortedByDescending { it.open }.firstOrNull()
}

/** The picked sheet's sizes (variant B), pinned by IncidentSheetLayoutTest. A change here is a design change: render variants first. */
object IncidentSheetLayout {
    /**
     * 24 from the sides, 10 above the triangle (under IosSheet's 16 content inset: 26 from the sheet's edge, iOS 28), 28 below
     * the last button; 14 between the parts. The corners and the grabber are IosSheet's since pm 2026-12-09 (match iOS: it was
     * a 28-cornered panel of its own with a 36×4 grabber, edge to edge).
     */
    val PAD_H = 24.dp
    val PAD_TOP = 10.dp
    val PAD_BOTTOM = 28.dp
    val GAP = 14.dp
    /** A 28 orange triangle ([Palette.warningMark]). */
    val GLYPH = 28.dp
    /** Two full-width capsule buttons, at least 48 tall; 4 more above them. */
    val BUTTON_MIN_H = 48.dp
    val BUTTONS_EXTRA_TOP = 4.dp
    /** The dimming behind it. */
    const val SCRIM_ALPHA = 0.45f
}

/**
 * The sheet itself (B): the grabber, the triangle, the title (closed or open form), the index's summary verbatim, "what happened"
 * (the incident page, the audits host), "show chats that may have been exposed" when [exposedCount] ≥ 1, and "got it".
 */
@Composable
internal fun IncidentSheetPanel(n: IncidentNotice.Notice, exposedCount: Int, onShowExposed: () -> Unit, onGotIt: () -> Unit, modifier: Modifier = Modifier) {
    val l = IncidentSheetLayout
    // the sheet (IosSheet) draws the ground, the corners and the grabber; the panel is the content alone
    Column(modifier.fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(start = l.PAD_H, end = l.PAD_H, top = l.PAD_TOP, bottom = l.PAD_BOTTOM).testTag("incidentSheet"), verticalArrangement = Arrangement.spacedBy(l.GAP)) {
        val colours = IncidentSheetColours.of(TeemoonColors.palette)
        TriangleGlyph(colours.triangle, l.GLYPH)
        Text(IncidentSheetCopy.drawn(IncidentSheetCopy.title(n)), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.label, modifier = Modifier.testTag("incidentSheet.title"))
        n.summary?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.secondaryLabel) }
        LinkLine(IncidentExposureCopy.DIVIDER_LINK, n.url, color = colours.link)
        Spacer(Modifier.height(l.BUTTONS_EXTRA_TOP))
        if (exposedCount >= 1) Box(Modifier.fillMaxWidth().heightIn(min = l.BUTTON_MIN_H).clip(CircleShape).border(1.dp, colours.showOutline, CircleShape)
            .clickable(onClick = onShowExposed).testTag("incidentSheet.showExposed"), contentAlignment = Alignment.Center) {
            Text(IncidentNoticeCopy.SHOW_AFFECTED, style = MaterialTheme.typography.labelLarge, color = colours.showText, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
        Box(Modifier.fillMaxWidth().heightIn(min = l.BUTTON_MIN_H).clip(CircleShape).background(colours.gotFill)
            .clickable(onClick = onGotIt).testTag("incidentSheet.gotIt"), contentAlignment = Alignment.Center) {
            Text(IncidentSheetCopy.GOT_IT, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = colours.gotText,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
}

/**
 * The sheet over the chat: IosSheet, as every other sheet (pm 2026-12-09, match iOS: iOS presents it as a system half sheet,
 * TrustUi112Views.swift:170, `.presentationDetents([.medium])` with the drag indicator), so it floats 8 in from the sides with
 * corners concentric with the screen's, at the medium detent. It rises when [notice] is set, and leaves on "got it", "show
 * chats…", a swipe down, a scrim tap or back. Every way out calls [onClosed] first (the device then counts it seen); "show
 * chats…" then [onShowExposed]. [animate] false draws it at rest (the snapshot tests).
 */
@Composable
internal fun IncidentSheetHost(notice: IncidentNotice.Notice?, exposedCount: Int, onClosed: (IncidentNotice.Notice) -> Unit, onShowExposed: () -> Unit, animate: Boolean = true) {
    // the last notice stays drawn while the sheet slides out
    var shown by remember { mutableStateOf<IncidentNotice.Notice?>(null) }
    if (notice != null) shown = notice
    val visible = notice != null
    // a trust screen: while it is up the chat under it draws no mascot or pattern (ThemeEngine.kt)
    if (visible) TrustSurface()
    BackHandler(enabled = visible) { onClosed(notice!!) }
    // The sheet takes the focus: a fresh near.ai chat focused its empty composer and the keyboard rose over the sheet,
    // hiding "got it" (proof clip, 2026-11-28). The chat also holds its composer's focus while the sheet is up (MainActivity).
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(visible) { if (visible) { focus.clearFocus(force = true); keyboard?.hide() } }
    // IosSheet keeps its gesture handlers across compositions: they read the notice and the callback live
    val current by rememberUpdatedState(notice)
    val closed by rememberUpdatedState(onClosed)
    // a trust screen: the theme's colours only, no display face or outline (LocalOnTrustSurface, as the trust ladder)
    androidx.compose.runtime.CompositionLocalProvider(LocalOnTrustSurface provides true) {
        // a swipe down or a scrim tap: the sheet slides out, then counts as closed
        IosSheet(visible = visible, tops = listOf(SheetDetents.MEDIUM), onDismiss = { current?.let(closed) }, grabber = true,
            scrimAlpha = IncidentSheetLayout.SCRIM_ALPHA, containerColor = TeemoonColors.groupedBackground, traceLabel = "sheet:incident", atRest = !animate) {
            shown?.let { n -> IncidentSheetPanel(n, exposedCount, onShowExposed = { onClosed(n); onShowExposed() }, onGotIt = { onClosed(n) }) }
        }
    }
}

/**
 * The incident sheet's colours by role: the maintainer's pick "1 · neutral" (pm, 2026-11-28, after "Colors are bad for near ai notice";
 * the variants in the planning notes). Orange is the trust warning, and only the triangle wears
 * it: "got it" is an acknowledgement, filled in ink with the sheet's ground as its text (as a neutral primary); "show chats
 * that may have been exposed" is outlined in secondary ink with ink text; "what happened" is a link: the accent, underlined
 * (TeemoonColors.link, pm 2026-11-29; it was the fixed #1A5FD0 / #0099FF). The dark "got it" was white on
 * #FF7A1A at 2.61:1. IncidentSheetColoursTest pins the pick and every pair's contrast.
 *
 * Backlog #9 (the maintainer 2026-12-10 on the 1.2.0 sheet in light, "Why is the color that awful"; pm's call for 1.2.1): the triangle
 * is the one warning orange, [Palette.warningMark] (systemOrange #FF9500 / #FF9F0A, not darkened; it was the text orange
 * #A84D08, which read brown), and the link is the THEME's link colour (palette.link; it read the tint, the same value in
 * every shipping theme today). WarningOrangeTokenTest holds the link at 4.5:1 on the sheet's ground in every theme.
 */
object IncidentSheetColours {
    data class Roles(val gotFill: Color, val gotText: Color, val showOutline: Color, val showText: Color, val link: Color, val triangle: Color)
    fun of(p: TeemoonPalette): Roles = Roles(
        gotFill = p.label, gotText = p.groupedBackground,
        showOutline = p.secondaryLabel, showText = p.label,
        link = p.link,
        triangle = Palette.warningMark.of(p.dark),
    )
}
