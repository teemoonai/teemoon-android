// android leads (1.1.2 trust UI, the maintainer's picks 1B / 3A / 4A / D1 / Q1, 2026-11-26; 2A's expert rung removed 2026-11-28, 1.1.1's restored in TrustScreen.kt): iOS ports these views from the commit that
// adds them. Layouts from the variant mocks (throwaway/112-trust-variants 245c2df0, never merged); the gaps and sizes are
// TrustUi112Layout's, pinned by TrustUi112LayoutTest. Every trust sentence is a value from the confidential types or a copy object.
package ai.teemoon.app

import ai.teemoon.chat.IncidentExposureCopy
import ai.teemoon.confidential.IncidentNotice
import ai.teemoon.confidential.IncidentNoticeCopy
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** The picked mocks' gaps and sizes, one place: the views read these and TrustUi112LayoutTest pins them. */
object TrustUi112Layout {
    /** The incident card (3A): 12 corners and padding, a 16 triangle, 10 to the text, 5 between lines. */
    val CARD_RADIUS = 12.dp
    val CARD_PAD = 12.dp
    val CARD_GLYPH = 16.dp
    /** The card's X (backlog #60, iOS): a 44 target in the card's corner, so the glyph centres 22 in from both edges. */
    val DISMISS_TARGET = 44.dp
    /** The text column's trailing padding beside the X: 44 − the card's padding, the target's width past the padding already there. */
    val DISMISS_TEXT_END = DISMISS_TARGET - CARD_PAD
    /** The xmark glyph inside the target, at 100% text (it grows with the text to 1.5×). */
    val DISMISS_GLYPH = 12.dp
    /** The 1B slot: a hairline, then the slot, 14 apart as the chain's rows. */
    val FOOT_GAP = 14.dp
    /** The divider (D1): a 1 dp orange rule dashed 4 on, 3 off; 4 between the rule, the sentence and the link. */
    val RULE = 1.dp
    val DASH_ON = 4.dp
    val DASH_OFF = 3.dp
    val RULE_GAP = 4.dp
}

// ── shared pieces ────────────────────────────────────────────────────────────────────────────────────────────────────

/** A link line: the approved "what happened" (or any title) and arrow.up.right, opening [url] outside the app. */
@Composable
internal fun LinkLine(text: String, url: String?, color: Color = TeemoonColors.link) {
    val uri = LocalUriHandler.current
    Row(Modifier.then(if (url != null) Modifier.clickable { runCatching { uri.openUri(url) } } else Modifier), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(text, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium, textDecoration = LinkUnderline), color = color)
        ArrowUpRightGlyph(color, 10.dp)
    }
}

// ── the expert rung's incidents (1.1.2 restore) ─────────────────────────────────────────────────────────────────────

/**
 * The incidents on this chat, in the expert rung that 1.1.1 shipped (restored 2026-11-28, the planning notes).
 * Kept from 1.1.2 by decision (a): the maintainer "Yes to all three" 2026-11-25 (the planning notes, a closed incident is
 * expert-only after window.to + 30 days) and "trust card + expert row stay" 2026-11-27 (the planning notes).
 * Drawn in 1.1.1's evidence style: the card surface and title of [EvidenceCard], one row per incident in [EvidenceRowView]'s
 * layout — the orange triangle while it warns on the everyday screen (the 3A card's glyph), the chain's grey "i" after.
 * Every word is approved copy: the title and section name (IncidentNoticeCopy), the summary verbatim, "what happened",
 * "show chats that may have been exposed" (ApprovedTrustUi112Test).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExpertIncidentsCard(incidents: List<IncidentNotice.Notice>, onShowExposed: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth().floatingSurface(themeCorners(CardRadii.trustCard(LocalLightStyle.current)), TeemoonColors.groupedCard, card = true)
        .padding(12.dp).testTag("expert.incidents"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(IncidentNoticeCopy.EXPERT_SECTION, style = MaterialTheme.typography.titleSmall)
        val markW = 16.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        incidents.forEach { n ->
            Row(Modifier.testTag("incident." + n.page), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.width(markW).padding(top = 2.dp)) {
                    if (n.everyday) TriangleGlyph(TeemoonColors.warningMark) else Text("i", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = TeemoonColors.secondaryLabel)
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(IncidentNoticeCopy.title(n), style = MaterialTheme.typography.bodyMedium)
                    n.summary?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = TeemoonColors.secondaryLabel) }
                    FlowRow(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinkLine(IncidentExposureCopy.DIVIDER_LINK, n.url)
                        if (onShowExposed != null) Text(IncidentNoticeCopy.SHOW_AFFECTED + " ›", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium), color = TeemoonColors.tint,
                            modifier = Modifier.clickable { onShowExposed() }.testTag("incident.showExposed"))
                    }
                }
            }
        }
    }
}

// ── 3A: the incident card ─────────────────────────────────────────────────────────────────────────────────────────

/**
 * The orange card above the proof (3A): the title, the index's summary verbatim, "what happened".
 *
 * [onDismiss] non-null draws the X (backlog #60, iOS TrustUi112Views.swift (iOS v1.3.0)): top right, a [TrustUi112Layout.DISMISS_TARGET]
 * target whose box sits in the card's corner, so the glyph centres 22 in from both edges; `xmark` in the secondary colour, labelled
 * "dismiss" ([IncidentNoticeCopy.DISMISS]). The text column keeps 44 − cardPad clear at its end so a wrapped title (largest text)
 * never runs under it. What a tap stores, and which card shows after, is the root's (the dismissal store); this view only calls back.
 */
@Composable
internal fun IncidentCard(n: IncidentNotice.Notice, onDismiss: (() -> Unit)? = null) {
    val tint = TeemoonColors.orange
    val l = TrustUi112Layout
    // no fill, the 40% orange edge only: on the 10% orange tint the orange title read 4.33-4.46:1 in light and blue's link
    // 4.26:1 (the sheet-contrast sweep, rendered pixels, 2026-11-30); on the sheet's own ground both read as their tokens do
    Box(Modifier.fillMaxWidth().clip(ContinuousCornerShape(l.CARD_RADIUS)).border(1.dp, tint.copy(alpha = 0.40f), ContinuousCornerShape(l.CARD_RADIUS))
        .testTag("trust.incidentCard")) {
        Row(Modifier.fillMaxWidth().padding(l.CARD_PAD), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.padding(top = 2.dp)) { TriangleGlyph(TeemoonColors.warningMark, l.CARD_GLYPH) }   // the mark (backlog #9); the title is text: the text orange
            Column(Modifier.weight(1f).padding(end = if (onDismiss != null) l.DISMISS_TEXT_END else 0.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(IncidentNoticeCopy.title(n), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = tint,
                    modifier = Modifier.testTag("trust.incidentCard.title"))
                n.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.label) }
                LinkLine(IncidentExposureCopy.DIVIDER_LINK, n.url)
            }
        }
        if (onDismiss != null) {
            Box(Modifier.align(Alignment.TopEnd).size(l.DISMISS_TARGET).clickable(onClick = onDismiss)
                .semantics { contentDescription = IncidentNoticeCopy.DISMISS; role = Role.Button }.testTag("trust.incidentCard.dismiss"),
                contentAlignment = Alignment.Center) {
                // the glyph follows the text size (to 1.5×, as the expert row's mark); the 44 target and its place never move
                LightGlyph(lightGlyphFor(Icons.Filled.Close)!!, TeemoonColors.secondaryLabel, l.DISMISS_GLYPH * LocalDensity.current.fontScale.coerceIn(1f, 1.5f))
            }
        }
    }
}

// ── 4A / D1: the exposure filter's pieces ────────────────────────────────────────────────────────────────────────────

/** The orange "may have been exposed" capsule under a marked chat's preview. */
@Composable
internal fun ExposureCapsule() = Box(Modifier.padding(top = 3.dp).testTag("threads.exposedBadge")) { CapsuleTag(IncidentExposureCopy.BADGE, CapsuleTone.WARNING) }

/** D1: an orange dashed rule after the last exposed message, the sentence centred under it (naming the incident that marked this chat), "what happened" below. */
@Composable
internal fun ExposureDividerView(d: ai.teemoon.chat.ExposureFilter.Divider) {
    val url = d.url
    val l = TrustUi112Layout
    val c = TeemoonColors.orange
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("chat.exposureDivider"), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(l.RULE_GAP)) {
        Canvas(Modifier.fillMaxWidth().height(l.RULE)) {
            drawLine(c, Offset(0f, 0f), Offset(size.width, 0f), l.RULE.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(l.DASH_ON.toPx(), l.DASH_OFF.toPx())))
        }
        Text(d.named.divider, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel, textAlign = TextAlign.Center)
        val uri = LocalUriHandler.current
        Text(IncidentExposureCopy.DIVIDER_LINK, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium, textDecoration = LinkUnderline), color = TeemoonColors.link,
            modifier = Modifier.clickable { runCatching { uri.openUri(url) } })
    }
}

