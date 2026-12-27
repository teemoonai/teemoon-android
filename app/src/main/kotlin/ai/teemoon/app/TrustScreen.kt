// ports: teemoon/Views/Chat/TrustLadderView+Hero.swift (iOS port pending (1.2.2); backlog #78 cause 3: the re-verify's small progress indicator, disabled while it runs)
// ports: teemoon/Views/Chat/TrustLadderView+Hero.swift (iOS v1.3.0; 1.1.1 audit A9: the ladder intro)
// Renders a TrustSnapshot: the hero verdict, then the everyday chain and
// pillars or the expert evidence — what you still trust, and the self-verify
// script. (The documented verification run itself is VerificationRun.kt's
// data; this screen reads the snapshot built from it, never the run.) It composes no trust language of its own (CONTRIBUTING.md:
// trust copy is data). Ports the shape of TrustLadderView / VerificationRunView.
package ai.teemoon.app

import ai.teemoon.confidential.EncryptedModelCTA
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.Icons
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.onGloballyPositioned
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** near.ai's TEE green (`teeVerified`), amber for advisories, red for breaks; the rest defers to the theme. */
@Composable
fun TrustTone.color(): Color = color(TeemoonColors.palette)

/** [color] in a given palette: the hero's tint, which the title lock follows (TitleLockTint). */
fun TrustTone.color(palette: TeemoonPalette): Color = when (this) {
    TrustTone.OK -> palette.green                   // TEE-verified (TeemoonColors.verified): the adaptive green, never the tint
    TrustTone.ADVISORY -> palette.orange
    TrustTone.FAILED -> palette.red
    TrustTone.VERIFYING, TrustTone.NEUTRAL -> palette.secondaryLabel
}

/**
 * The tone as a MARK — the hero's shield, the title lock, a warning triangle — rather than text (backlog #9, pm's call for 1.2.1
 * after the maintainer 2026-12-10 "Why is the color that awful" and 2026-12-12 "the attestation lock and the title lock should have same
 * color"): the orange state is the one warning orange, [Palette.warningMark] (systemOrange #FF9500 / #FF9F0A); orange TEXT keeps
 * [color] (#A84D08 in light, for contrast). The title lock is this colour of the hero (TitleLockTint), so lock == hero holds.
 */
fun TrustTone.markColor(palette: TeemoonPalette): Color = if (this == TrustTone.ADVISORY) Palette.warningMark.of(palette.dark) else color(palette)

/** [markColor] in the current palette. */
@Composable
fun TrustTone.markColor(): Color = markColor(TeemoonColors.palette)

enum class TrustRung(val label: String) { EVERYDAY("everyday"), EXPERT("expert"); val showsValues get() = this == EXPERT; val showsLinks get() = this == EXPERT }

@Composable
fun TrustScreen(
    snapshot: TrustSnapshot,
    onBack: () -> Unit,
    onReverify: () -> Unit,
    /** Copies the self-verify script; null hides the button. */
    onCopyScript: ((String) -> Unit)? = null,
    /**
     * The way forward from a chat that cannot be attested (TrustLadderView+None's last button).
     *
     * Resolved by the caller, because it depends on whether a USABLE near.ai key exists on this phone and only the
     * app state knows. `:confidential`'s EncryptedModelCTA has carried both states and the rule that a keyless setup
     * must not open the picker since 2026-09-12 — and nothing rendered it until now, so `offersEncryptedModels` was
     * computed on every not-attestable screen and read by no one. Exactly the 2026-09-20 defect shape: the policy
     * was right and was never reached.
     */
    encryptedModelCTA: EncryptedModelCTA? = null,
    onEncryptedModelCTA: ((EncryptedModelCTA) -> Unit)? = null,
    initialRung: TrustRung = TrustRung.EVERYDAY,
    /** Q1: the expert view's incidents row opens the chats list filtered to the chats that may have been exposed; null hides it. */
    onShowExposed: (() -> Unit)? = null,
    /**
     * The everyday incident card (3A) to draw: the root passes the dismissal rule's card (the strongest everyday notice not dismissed,
     * backlog #60). The default is the snapshot's own, undismissable; the expert incidents card always reads [TrustSnapshot.incidents].
     */
    incidentCard: ai.teemoon.confidential.IncidentNotice.Notice? = snapshot.everydayIncident,
    /** The card's X; null draws none. */
    onDismissIncidentCard: ((ai.teemoon.confidential.IncidentNotice.Notice) -> Unit)? = null,
) {
    // TrustLadderView.body (81107be, unchanged on main): hero, the rung picker, the chain, then known code / hardware /
    // transport / disclosed limits / residual trust / re-verify — the sections read the rung themselves. Nothing else:
    // the everyday rung is the chain and "what you still trust", and the sheet opens no second sheet.
    var rung by rememberSaveable { mutableStateOf(initialRung) }
    // a trust screen: the theme's ground, surface and ink, never its mascot or pattern (ThemeEngine.kt, LocalOnTrustSurface)
    TrustSurface()
    androidx.compose.runtime.CompositionLocalProvider(LocalOnTrustSurface provides true) {
    // the sheet's grouped ground (elevated in dark), not the window's black — black on black erased the sheet's edges
    Column(Modifier.fillMaxSize().background(TeemoonColors.groupedBackground).statusBarsPadding().navigationBarsPadding().imePadding()) {
        // the bar is pinned; the ladder scrolls UNDER it, into its band (SheetHeaderBand; a sheet's toolbar on iOS)
        val ladder = rememberScrollState()
        val jumpScope = androidx.compose.runtime.rememberCoroutineScope()
        val spots = remember(ladder) { SectionSpots(jumpScope, ladder) }
        val underBar by remember(ladder) { androidx.compose.runtime.derivedStateOf { ladder.value > 0 } }
        SheetHeaderScaffold(header = { NavBar("who can read this?", leading = { CircleButton(Icons.Filled.Close, "close", onBack) }) },
            scrolled = { underBar }, modifier = Modifier.weight(1f).fillMaxWidth()) { barHeight ->
        Column(Modifier.fillMaxSize().verticalScroll(ladder)) {
        // TrustLadderView.swift:151, .padding(20) under the bar
        Column(spots.pageModifier.padding(start = 20.dp, end = 20.dp, top = barHeight + 20.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(26.dp)) {   // the hero sits 30pt under the bar on the tag
        val none = snapshot.none
        if (none != null) {
            NoneView(none, rung, if (none.offersEncryptedModels) encryptedModelCTA else null, onEncryptedModelCTA, incident = incidentCard, onDismissIncident = onDismissIncidentCard)
        } else {
            Hero(snapshot, onReverify)
            // 3A: an incident in its everyday period is an orange card above the proof, its summary verbatim
            if (rung == TrustRung.EVERYDAY) incidentCard?.let { n -> IncidentCard(n, onDismissIncidentCard?.let { d -> { d(n) } }) }
            RungPicker(rung) { rung = it }
            val uri = LocalUriHandler.current
            val copy: (String) -> Unit = { v -> onCopyScript?.invoke(v) }
            // the expert view's links go to its own sections (iOS expertJump)
            val clear = with(androidx.compose.ui.platform.LocalDensity.current) { (barHeight + SheetHeaderBand.BELOW + SheetHeaderBand.FADE).toPx() }
            // an incident's link leaves for its page; every other jump is "see the proof", the expert rung
            val jump: (ChainNode) -> Unit = { n -> n.jumpTarget?.takeIf { it.startsWith("https://") }?.let { runCatching { uri.openUri(it) } } ?: run { val shown = rung; rung = TrustRung.EXPERT; if (shown == TrustRung.EXPERT) spots.go(n.jumpTarget ?: n.jumpTitle, clear) else spots.go(SectionSpots.CHAIN, clear, laterFrames = 2) } }
            if (rung == TrustRung.EVERYDAY) {
                // chainSection: the headline, then the rail (1.1.2's ladder: no running-code comparison), then 1B's slot
                Column(verticalArrangement = Arrangement.spacedBy(TrustUi112Layout.FOOT_GAP)) {
                    Text("how your message reaches ${snapshot.modelName}", style = MaterialTheme.typography.titleSmall)
                    ChainRail(TrustChain.everyday(snapshot.verdict.everydayLadder, halted = snapshot.chainHalted), rung, onJump = jump)
                    snapshot.verdict.everydayFoot?.let { foot ->
                        // set apart by a hairline: it is not a step your words take
                        androidx.compose.material3.HorizontalDivider(color = TeemoonColors.separator, thickness = 0.5.dp)
                        Box(Modifier.testTag("trust.foot." + foot.id)) { ChainRail(TrustChain.everyday(listOf(foot)).map { n -> if (foot.id == "incident") n.copy(jumpTitle = ai.teemoon.chat.IncidentExposureCopy.DIVIDER_LINK) else n }, rung, onJump = jump) }
                    }
                }
                // No pillar cards here. iOS drew the three pillars (8df024e) and replaced them with this chain in the
                // trust-ladder redesign (6e7112e, 2026-07-18) — before the port began; the Android screen was built
                // over AttestationSummary.pillars, which iOS keeps only as data, and rendered them under the chain for
                // three weeks (found 2026-09-24 in the first side-by-side capture).
                EvidenceCard("what you still trust", "") {
                    TrustRow("shield.lefthalf.filled", snapshot.expert.residualEveryday)
                }
            } else {
                // The expert rung as 1.1.1 shipped it (the maintainer 2026-11-28, the planning notes: "i didnt want
                // attesrstion expert to chabge"): the expert chain, known code, genuine hardware, the model node's tls key,
                // disclosed limits, what you still trust, re-check. One addition, the incidents card (the maintainer "Yes to all three",
                // 2026-11-25; "trust card + expert row stay", 2026-11-27): a closed incident is expert-only after its 30 days.
                Column(spots.at(SectionSpots.CHAIN), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("how your message reaches ${snapshot.modelName}", style = MaterialTheme.typography.titleSmall)
                    ChainRail(snapshot.expertNodes, rung, onJump = jump, onCopy = copy)
                }
                if (snapshot.incidents.isNotEmpty()) ExpertIncidentsCard(snapshot.incidents, onShowExposed)
                val x = snapshot.expert; val toHome: (ai.teemoon.confidential.NearHome) -> Unit = { spots.go(it.title, clear) }
                // known code: the enclave groups — every image the quote measures, traced to public source
                Section("known code", x.knownCodeIntro, spots.at("known code")) {
                    // the errors of an enclave this card has no group for
                    listOf(ai.teemoon.confidential.NearHome.MODEL_ENCLAVE, ai.teemoon.confidential.NearHome.GATEWAY_ENCLAVE).filter { home -> x.enclaveGroups.none { it.primary == (home == ai.teemoon.confidential.NearHome.MODEL_ENCLAVE) } }
                        .forEach { home -> x.errors[home]?.let { SectionErrorView(it, copy) } }
                    x.enclaveGroups.forEach { EnclaveGroupView(it, rung, onCopy = { v -> onCopyScript?.invoke(v) }, scope = if (it.primary) x.scope else null,
                        error = x.errors[if (it.primary) ai.teemoon.confidential.NearHome.MODEL_ENCLAVE else ai.teemoon.confidential.NearHome.GATEWAY_ENCLAVE],
                        mark = x.cards[if (it.primary) ai.teemoon.confidential.NearHome.MODEL_ENCLAVE else ai.teemoon.confidential.NearHome.GATEWAY_ENCLAVE],
                        proof = x.proofs[if (it.primary) ai.teemoon.confidential.NearHome.MODEL_ENCLAVE else ai.teemoon.confidential.NearHome.GATEWAY_ENCLAVE] ?: ai.teemoon.confidential.CardProof()) }
                    x.knownCodeEmpty?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel) }
                    x.auditStamp?.let { Text(it.text, style = MaterialTheme.typography.labelSmall, color = if (it.stale) TrustTone.ADVISORY.color() else TeemoonColors.secondaryLabel) }
                }
                if (x.hardware.isNotEmpty()) Box(spots.at("genuine hardware")) { EvidenceCard("genuine hardware", x.hardwareSubtitle) { x.hardware.forEach { EvidenceRowView(it, onCopy = copy, onJump = toHome) } } }
                x.transport?.let { Box(spots.at(ExpertSections.TRANSPORT_TITLE)) { EvidenceCard(ExpertSections.TRANSPORT_TITLE, ExpertSections.TRANSPORT_SUBTITLE) { EvidenceRowView(it, onCopy = copy, onJump = toHome) } } }
                EvidenceCard("disclosed limits", "") {
                    x.limits.forEach { (title, detail) -> LimitRow(title, detail) }
                }
                EvidenceCard("what you still trust", "checks reduce what you have to trust. they can't remove it.") {
                    x.residualExpert.forEach { (icon, text) -> TrustRow(icon, text) }
                }
                ReverifySection(snapshot, onCopyScript)
            }
        }
        }
        // TrustLadderView: `.padding(20)` on the whole document, and the scroll view's safe area below it
        SheetScrollEnd(extra = 12.dp)
            }
        }
    }
    }
}

/** RungPicker: "show me the proof as…" over the everyday / expert segments. */
@Composable
internal fun RungPicker(rung: TrustRung, onPick: (TrustRung) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        EllipsisText("show me the proof as…", style = MaterialTheme.typography.labelSmall, color = TeemoonColors.secondaryLabel)
        SegmentedPicker(TrustRung.entries.map { it.label }, TrustRung.entries.indexOf(rung), { onPick(TrustRung.entries[it]) })
    }
}

/** TrustLadderView+Hero.hero: the 40pt glyph in the hero colour, the title, the subtitle, the stamp line with re-verify. */
@Composable
internal fun Hero(s: TrustSnapshot, onReverify: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HeroGlyph(s.summary.headerIcon, s.heroTone.markColor())   // a mark: the warning orange when orange (backlog #9)
        Text(s.verdict.heroTitle, style = MaterialTheme.typography.headlineLarge)   // TrustLadderView+Hero: .title.weight(.bold), 28pt
        Text(s.verdict.heroSubtitle, style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.secondaryLabel)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 2.dp)) {
            // #131: the status line is the stamp, or the re-verify's own state: "checking again…" while its fetch runs, then the attempt
            // and its time while a check still fails, so a second failure doesn't look like nothing happened. The words are ReverifyStatus's;
            // only the clock time is formatted here, in the device's own 12/24-hour format. The line may wrap under itself (three rows at most);
            // the button keeps its place at the line's end.
            val status = s.reverifyStatus
            val context = androidx.compose.ui.platform.LocalContext.current
            val (line, tag) = when (status) {
                ai.teemoon.confidential.ReverifyStatus.Checking -> ai.teemoon.confidential.ReverifyStatus.CHECKING to "trust.status.checking"
                is ai.teemoon.confidential.ReverifyStatus.Tried -> ai.teemoon.confidential.ReverifyStatus.line(status,
                    android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(status.at.toEpochMilli()))) to "trust.status.tried"
                null -> s.metaLine to "trust.status"
            }
            if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.labelSmall, color = TeemoonColors.secondaryLabel, maxLines = 3,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).testTag(tag))
            // backlog #78: while a re-verify's fetch runs, the small progress indicator the ladder already draws ("verifying recipe…") in
            // place of the arrow, and the button is disabled (iOS port pending (1.2.2)). The gate reads nothing of it.
            val running = s.reverifying
            Row(Modifier.testTag("trust.reverify").clickable(enabled = !running, onClick = onReverify)
                .semantics(mergeDescendants = true) { contentDescription = if (running) A11yLabels.RE_RUN_VERIFICATION_RUNNING else A11yLabels.RE_RUN_VERIFICATION },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (running) Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator(Modifier.size(10.dp).testTag("trust.reverifying"), color = TeemoonColors.secondaryLabel, strokeWidth = 1.5.dp)
                }
                else Icon(Icons.Filled.Refresh, null, tint = TeemoonColors.tint, modifier = Modifier.size(14.dp))
                Text("re-verify", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium), color = if (running) TeemoonColors.secondaryLabel else TeemoonColors.tint, maxLines = 1, softWrap = false)
            }
        }
    }
}

/**
 * The hero glyph, from the summary's SF symbol name (AttestationSummary.headerIcon): a shield for the sealed
 * states, a laptop with a lock for a home server, a phone for on-device — drawn, 40pt, in the hero colour.
 */
@Composable
fun HeroGlyph(symbol: String, color: Color, modifier: Modifier = Modifier) {
    val mark = when {
        "xmark" in symbol -> "×"; "exclamationmark" in symbol -> "!"; "questionmark" in symbol -> "?"; "checkmark" in symbol -> "✓"; "lock" in symbol -> "🔒"; else -> ""
    }
    // SF's laptopcomputer at 40pt is a wide glyph (~56pt across on the tag's capture); the others are square
    val wide = "laptop" in symbol || "desktopcomputer" in symbol
    // the mark is text and grows with the reader's text size, so the shape grows with it: at 200% a fixed 44dp shield
    // had the ✓ spilling out of it (A6 screen check, pm 2026-11-06)
    val grow = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
    Box(modifier.size((if (wide) 60.dp else 48.dp) * grow), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size((if (wide) 60.dp else 44.dp) * grow)) {
            val w = size.width; val h = size.height
            if ("shield" in symbol) {
                val path = Path().apply {
                    moveTo(w * 0.5f, h * 0.04f); lineTo(w * 0.92f, h * 0.2f)
                    cubicTo(w * 0.92f, h * 0.62f, w * 0.72f, h * 0.86f, w * 0.5f, h * 0.98f)
                    cubicTo(w * 0.28f, h * 0.86f, w * 0.08f, h * 0.62f, w * 0.08f, h * 0.2f); close()
                }
                drawPath(path, color)
            } else if ("laptop" in symbol || "desktopcomputer" in symbol) {
                drawRoundRect(color, topLeft = Offset(w * 0.12f, h * 0.18f), size = Size(w * 0.76f, h * 0.5f), cornerRadius = CornerRadius(w * 0.06f), style = Stroke(w * 0.07f))
                drawRect(color, topLeft = Offset(w * 0.02f, h * 0.72f), size = Size(w * 0.96f, h * 0.07f))
            } else if ("iphone" in symbol || "phone" in symbol) {
                drawRoundRect(color, topLeft = Offset(w * 0.28f, h * 0.04f), size = Size(w * 0.44f, h * 0.92f), cornerRadius = CornerRadius(w * 0.1f), style = Stroke(w * 0.07f))
            } else {
                drawCircle(color, radius = w * 0.46f, style = Stroke(w * 0.07f))
            }
        }
        if (mark.isNotEmpty()) Text(mark, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = if ("shield" in symbol) TeemoonColors.groupedBackground else color, modifier = Modifier.padding(top = if ("laptop" in symbol) 0.dp else 2.dp))
    }
}

/** SF `lock.open` at 40pt — the body with the shackle swung open to one side. */
@Composable
private fun OpenLockGlyph(color: Color) {
    Canvas(Modifier.size(44.dp)) {
        val w = size.width; val h = size.height
        val stroke = Stroke(w * 0.09f, cap = StrokeCap.Round)
        drawRoundRect(color, topLeft = Offset(w * 0.14f, h * 0.46f), size = Size(w * 0.58f, h * 0.44f), cornerRadius = CornerRadius(w * 0.1f))
        drawArc(color, startAngle = 180f, sweepAngle = 180f, useCenter = false, topLeft = Offset(w * 0.5f, h * 0.08f), size = Size(w * 0.42f, h * 0.44f), style = stroke)
        drawLine(color, Offset(w * 0.92f, h * 0.3f), Offset(w * 0.92f, h * 0.46f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
    }
}

/** ChainRailView: each node on a spine — the status circle, then a 2pt segment to the next node (dashed red after a break). */
@Composable
internal fun ChainRail(nodes: List<ChainNode>, rung: TrustRung, onJump: (ChainNode) -> Unit, onCopy: (String) -> Unit = {}) {
    val uri = LocalUriHandler.current
    Column {
        nodes.forEachIndexed { index, node ->
            val last = index == nodes.lastIndex
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.width(26.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    StatusIcon(node)
                    if (!last) {
                        val segment = when {
                            // the line into a greyed or failing step is grey too: nothing green leads into a halted chain or a red ✕
                            // under a block nothing leads green into a check that couldn't finish (iOS TrustVerdict.greyRails)
                            node.dimmed || nodes[index + 1].status == ChainNode.Status.FAIL || nodes[index + 1].status == ChainNode.Status.ALERT && nodes.any { it.dimmed } ||
                                (nodes[index + 1].dimmed || nodes[index + 1].status == ChainNode.Status.NOT_CHECKED) && node.status != ChainNode.Status.FAIL -> TeemoonColors.separator
                            node.status == ChainNode.Status.OK || node.status == ChainNode.Status.ORIGIN || node.status == ChainNode.Status.INFO -> TeemoonColors.verified.copy(alpha = 0.55f)
                            node.status == ChainNode.Status.ALERT -> TeemoonColors.orange.copy(alpha = 0.55f)
                            node.status == ChainNode.Status.FAIL -> TeemoonColors.red
                            else -> TeemoonColors.separator
                        }
                        Canvas(Modifier.width(2.dp).weight(1f)) {
                            if (node.status == ChainNode.Status.FAIL) drawLine(segment, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), strokeWidth = size.width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx())))
                            else drawRect(segment)
                        }
                    }
                }
                Column(Modifier.weight(1f).padding(bottom = if (last) 2.dp else 22.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    val title = if (rung == TrustRung.EVERYDAY) node.everydayTitle ?: node.title else node.title
                    val detail = if (rung == TrustRung.EVERYDAY) node.everydayDetail ?: node.detail else node.detail
                    val titleColor = when { node.dimmed || node.status == ChainNode.Status.NOT_CHECKED -> TeemoonColors.secondaryLabel; node.status == ChainNode.Status.FAIL -> TeemoonColors.red; node.status == ChainNode.Status.ALERT -> TeemoonColors.orange; else -> TeemoonColors.label }
                    Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = titleColor)
                    // an empty detail draws no line: the incident's slot is its title and its link (3A), and a blank line read as a gap
                    if (detail.isNotEmpty()) Text(proofText(detail, tokenColor = TeemoonColors.label, proseColor = TeemoonColors.secondaryLabel), style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel.copy(alpha = if (node.dimmed) 0.55f else 1f))
                    node.part?.let { part ->
                        Text(part.title, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = titleColor, modifier = Modifier.padding(top = 5.dp))
                        Text(part.detail, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel.copy(alpha = if (node.dimmed) 0.55f else 1f))
                    }
                    if (rung == TrustRung.EXPERT) { node.line?.let { Text(ai.teemoon.confidential.NearFailureText.clean(it), style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel) }; NearFailureRows(node.errors, onCopy, node.detail) }
                    if (rung.showsValues) node.value?.let { ValuePill(it, node.copyValue) }
                    val showJump = node.jumpTitle != null && (rung.showsLinks || node.jumpAtEveryday)
                    // LinkFlow, not a Row: a link that doesn't fit starts a new line instead of squeezing (2026-11-01)
                    if (showJump || (rung.showsLinks && node.links.isNotEmpty())) LinkFlow(Modifier.padding(top = 2.dp)) {
                        if (showJump) Text("${node.jumpTitle} ${if (node.jumpTarget?.startsWith("https://") == true) "↗" else if (node.jumpUp) "↑" else "↓"}", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium, textDecoration = LinkUnderline), color = TeemoonColors.link, modifier = Modifier.clickable { onJump(node) })
                        if (rung.showsLinks) node.links.forEach { l -> Text("${l.title} ↗", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium, textDecoration = LinkUnderline), color = TeemoonColors.link, modifier = Modifier.clickable { runCatching { uri.openUri(l.url) } }) }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusIcon(node: ChainNode) {
    val size = 26.dp
    // a step greyed by a block, a stale record or an earlier failure was not checked: an empty grey ring — a ✓ reads as
    // passed (pm on trust-blocked-chain-and-gateway-row, 2026-11-06)
    if (node.status == ChainNode.Status.NOT_CHECKED || node.dimmed && node.status != ChainNode.Status.ORIGIN && node.status != ChainNode.Status.FAIL) {
        Box(Modifier.size(size).padding(3.dp).border(1.5.dp, TeemoonColors.secondaryLabel, CircleShape))
        return
    }
    when (node.status) {
        ChainNode.Status.ORIGIN -> Box(Modifier.size(size).clip(CircleShape).background(TeemoonColors.fill), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Lock, null, tint = TeemoonColors.secondaryLabel, modifier = Modifier.size(12.dp))
        }
        ChainNode.Status.OK -> FilledCircleGlyph("✓", if (node.dimmed) TeemoonColors.secondaryLabel else TeemoonColors.verified)
        ChainNode.Status.ALERT -> Text("⚠", color = TeemoonColors.warningMark, style = MaterialTheme.typography.titleMedium)
        ChainNode.Status.INFO -> FilledCircleGlyph("i", TeemoonColors.secondaryLabel)
        ChainNode.Status.FAIL -> FilledCircleGlyph("×", TeemoonColors.red)
        // the spoke wheel, whole in every frame: Material's arc is a "," in a still (trust-pending-state Q5, the maintainer 2026-11-06)
        ChainNode.Status.NOT_CHECKED -> Unit   // the ring above
        ChainNode.Status.PENDING -> SpokeSpinner(TeemoonColors.secondaryLabel, Modifier.size(16.dp))
    }
}

/** checkmark.circle.fill and friends: a filled disc with the mark in the ground colour. */
@Composable
fun FilledCircleGlyph(mark: String, color: Color, size: Dp = 22.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        // The mark is sized to the disc, not the font scale: at 200% a text-sized "✓" outgrew the 22 dp disc and was
        // clipped to a stroke (pm, trust-pending goldens 2026-11-06).
        val markSize = with(androidx.compose.ui.platform.LocalDensity.current) { (size * 0.6f).toSp() }
        Text(mark, color = TeemoonColors.groupedBackground, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, fontSize = markSize, lineHeight = markSize))
    }
}

/** limitRow: a minus in a circle, the title, the detail. */
@Composable
internal fun LimitRow(title: String, detail: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(18.dp).border(1.5.dp, TeemoonColors.secondaryLabel, CircleShape), contentAlignment = Alignment.Center) { Box(Modifier.size(width = 8.dp, height = 1.5.dp).background(TeemoonColors.secondaryLabel)) }
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
        }
    }
}

@Composable
private fun Section(title: String, subtitle: String?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            content()
        }
    }
}

@Composable
internal fun TrustRow(icon: String, text: String) {
    // trustRow: the symbol in tertiary at a fixed 18pt column, the line in secondary, `**bold**` honoured as in Text(.init()).
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        val tint = TeemoonColors.tertiaryLabel
        Box(Modifier.width(18.dp).padding(top = 2.dp), contentAlignment = Alignment.Center) {
            when (icon) {
                "eye" -> EyeGlyph(tint = tint, sizeDp = 16.dp)
                "chevron.left.forwardslash.chevron.right" -> CodeGlyph(tint, 16.dp)
                "cpu" -> CpuGlyph(tint, 16.dp)
                else -> HalfShieldGlyph(tint, 16.dp)
            }
        }
        val parts = text.split("**")
        Text(buildAnnotatedString {
            parts.forEachIndexed { i, part -> if (i % 2 == 1) with(this) { pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold)); append(part); pop() } else append(part) }
        }, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
    }
}

@Composable
internal fun ReverifySection(s: TrustSnapshot, onCopyScript: ((String) -> Unit)?) {
    // TrustLadderView+Sections.reverifySection: re-run the published checks yourself, with the generated script inline.
    // Expert-only — everyday stays calm reassurance, and the "show me the proof as… expert" control is the path here,
    // so verifiability is offered, not hidden. (The report export and the cloud-verifier link live in
    // VerificationRunView, which iOS's ladder does not present.)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("re-check the live service yourself", style = MaterialTheme.typography.titleSmall)
            Text("copy this into your terminal to re-verify on your own machine, with your own fresh nonces.", style = MaterialTheme.typography.labelSmall, color = TeemoonColors.secondaryLabel)
        }
        s.selfVerifyScript?.let { script -> SelfVerifyScriptCard(script, onCopy = { onCopyScript?.invoke(it) }) }
    }
}

@Composable
private fun NoneView(
    n: NoneScreen,
    rung: TrustRung = TrustRung.EVERYDAY,
    cta: EncryptedModelCTA? = null,
    onCTA: ((EncryptedModelCTA) -> Unit)? = null,
    /** 3A on a plain near.ai chat: the incident's card under the hero, at both rungs (the none view has no incidents section). */
    incident: ai.teemoon.confidential.IncidentNotice.Notice? = null,
    onDismissIncident: ((ai.teemoon.confidential.IncidentNotice.Notice) -> Unit)? = null,
) {
    // TrustLadderView+None: lock.iphone / lock.laptopcomputer at 40pt in teeVerified (lock.open in secondary for an
    // unsealed cloud model), the title at title size, the lead, then the rows with checkmark.circle.fill / minus.circle.
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (n.heroSymbol) {
            "lock.iphone" -> LocalityGlyph(WhereLocality.PHONE, TeemoonColors.verified, sizeDp = 44.dp)
            // `lock.laptopcomputer` at 40pt semibold draws ~74pt wide
            "lock.laptopcomputer" -> LaptopLockGlyph(TeemoonColors.verified, sizeDp = 76.dp)
            else -> OpenLockGlyph(TeemoonColors.secondaryLabel)
        }
        Text(n.heroTitle, style = MaterialTheme.typography.headlineLarge)   // TrustLadderView+None: .title.weight(.bold), 28pt
        Text(n.heroLead, style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.secondaryLabel)
    }
    incident?.let { n -> IncidentCard(n, onDismissIncident?.let { d -> { d(n) } }) }
    Section("what this means", "the whole picture — nothing hidden.") {
        n.rows.forEach { r ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (r.positive) FilledCircleGlyph("✓", TeemoonColors.verified)
                else Box(Modifier.size(22.dp).border(1.5.dp, TeemoonColors.secondaryLabel, CircleShape), contentAlignment = Alignment.Center) { Box(Modifier.size(width = 9.dp, height = 1.5.dp).background(TeemoonColors.secondaryLabel)) }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(r.title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                    Text(r.detail, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
                }
            }
        }
    }
    // Expert: the technical reason there is nothing to attest. Everyday readers are told what it MEANS above;
    // this is the same fact in the vocabulary someone would use to check it.
    if (rung == TrustRung.EXPERT && n.technicalReasons.isNotEmpty()) {
        EvidenceCard("why there's nothing to attest", "the technical reason, for the record.") {
            n.technicalReasons.forEach { (title, detail) -> LimitRow(title, detail) }
        }
    }
    n.footnote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel) }
    // The constructive way out. Low-key and last, after the explanation — it is an offer, not a warning.
    if (cta != null && onCTA != null) {
        Column(
            Modifier.fillMaxWidth().clip(themeCorners(12.dp)).background(TeemoonColors.verified.copy(alpha = 0.14f))
                .clickable { onCTA(cta) }.padding(14.dp).testTag("trust.encryptedModelCTA"),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShieldCheckGlyph(TeemoonColors.verified)
                Text(cta.title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = TeemoonColors.verified, modifier = Modifier.weight(1f))
                Text("→", style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.verified)
            }
            Text(cta.detail, style = MaterialTheme.typography.labelSmall, color = TeemoonColors.secondaryLabel)
        }
    }
}

/** `checkmark.shield.fill`: a filled shield with a check cut out of it. */
@Composable
private fun ShieldCheckGlyph(color: Color, sizeDp: Dp = 18.dp) {
    val ground = TeemoonColors.groupedBackground   // read in composition: a DrawScope is not @Composable
    Canvas(Modifier.size(sizeDp)) {
    val w = size.width; val h = size.height
    val shield = Path().apply {
        moveTo(w * 0.5f, h * 0.06f); lineTo(w * 0.90f, h * 0.22f)
        lineTo(w * 0.90f, h * 0.52f); cubicTo(w * 0.90f, h * 0.78f, w * 0.72f, h * 0.90f, w * 0.5f, h * 0.96f)
        cubicTo(w * 0.28f, h * 0.90f, w * 0.10f, h * 0.78f, w * 0.10f, h * 0.52f)
        lineTo(w * 0.10f, h * 0.22f); close()
    }
    drawPath(shield, color)
    // the check, drawn in the ground colour so the shield reads as filled rather than outlined
    val tick = Stroke(width = w * 0.11f, cap = StrokeCap.Round)
    drawLine(ground, Offset(w * 0.30f, h * 0.50f), Offset(w * 0.44f, h * 0.64f), strokeWidth = tick.width, cap = tick.cap)
    drawLine(ground, Offset(w * 0.44f, h * 0.64f), Offset(w * 0.71f, h * 0.36f), strokeWidth = tick.width, cap = tick.cap)
    }
}

/**
 * The expert view's sections as places a link goes to, by name. A jump puts the section's top just clear of the pinned bar and its
 * fade, as far as the page's end allows (iOS `scrollTo(_:anchor: .top)`): bringIntoView only brought it into view, and the page runs
 * under the bar, so a section came to rest behind it or at the screen's foot (2026-12-26).
 */
internal class SectionSpots(private val scope: kotlinx.coroutines.CoroutineScope, private val scroll: androidx.compose.foundation.ScrollState) {
    private val spots = HashMap<String, androidx.compose.ui.layout.LayoutCoordinates>()
    /** The page's own column: a section's place in it is how far to scroll. */
    private var page: androidx.compose.ui.layout.LayoutCoordinates? = null
    val pageModifier: Modifier = Modifier.onGloballyPositioned { page = it }
    fun at(name: String): Modifier = Modifier.onGloballyPositioned { spots[name] = it }
    /** A step of the chain has no place of its own: the chain is one. [clear]: the bar and its fade, px. [laterFrames]: the section is composed by this tap. */
    fun go(name: String?, clear: Float, laterFrames: Int = 0) {
        scope.launch {
            repeat(laterFrames) { androidx.compose.runtime.withFrameNanos { } }
            val spot = listOf(spots[name], spots[CHAIN]).firstOrNull { it?.isAttached == true } ?: return@launch
            val top = page?.takeIf { it.isAttached }?.localPositionOf(spot, Offset.Zero)?.y ?: return@launch
            scroll.animateScrollTo((top - clear).roundToInt().coerceIn(0, scroll.maxValue))
        }
    }
    companion object { const val CHAIN = "chain" }
}
