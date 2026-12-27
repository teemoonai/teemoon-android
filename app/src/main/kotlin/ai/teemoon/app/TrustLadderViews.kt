// ports: teemoon/Views/Chat/EnclaveGroupView.swift, TrustSeamDivider.swift, NoActionLogNotice.swift, RecipeCardView.swift,
//        ImageRowView.swift, NodeEgressSection.swift, FableAuditBlock.swift (iOS v1.3.0; TrustSeamDivider.swift (iOS v1.3.0)) — every branch, in the same
//        registers. (These were one 892-line TrustLadderKnownCode.swift until iOS split them into "honest filenames"
//        in 4f367df on 2026-08-30 — two days BEFORE the 2026-09-01 baseline, so the old name never existed at the sha
//        this header pins to. Corrected 2026-09-22.) teemoon/Views/Chat/TrustLadder.swift (iOS v1.3.0)
//        (ValuePill), teemoon/Views/Chat/VerificationRunView.swift (iOS v1.3.0; proofText), teemoon/Views/Chat/TrustLadderView+Sections.swift (iOS v1.3.0)
//        (EvidenceCard / EvidenceRowView) — the section views, rebuilt in Compose. Registers, as the Swift keeps them: teeVerified for
//        facts that are the design working, red only for tamper evidence, orange for what cannot be checked, secondary for plain facts.
package ai.teemoon.app

import androidx.compose.ui.platform.testTag
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.AuditVerdictClass
import ai.teemoon.confidential.EnclaveGroup
import ai.teemoon.confidential.GuestOSDraftCopy
import ai.teemoon.confidential.GuestOSProvenance
import ai.teemoon.confidential.ImageEntry
import ai.teemoon.confidential.MeasuredConfig
import ai.teemoon.confidential.ModelLayerVerification
import ai.teemoon.confidential.NodeFinding
import ai.teemoon.confidential.PlaintextExposure
import ai.teemoon.confidential.StepState
import ai.teemoon.confidential.CardMark
import ai.teemoon.confidential.CardProof
import ai.teemoon.confidential.DeployLogBinding
import ai.teemoon.confidential.TrustScopeLine
import ai.teemoon.confidential.TrustScopeText
import ai.teemoon.confidential.NearTrustScope
import ai.teemoon.confidential.partitionRecipeRows
import ai.teemoon.confidential.splitNodeFindings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.Icons
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp

// MARK: - Pure

/** ImageRowView's tiering: who sees plaintext outright, who could reach it, who sees metrics, who forwards logs. */
object ImageRowPresentation {
    /** An image name with line-break chances after "/" and before "@" (zero-width spaces), so it wraps there, not mid-word. */
    fun breakable(name: String): String = name.replace("/", "/\u200B").replace("@", "\u200B@")

    fun tier(image: ImageEntry): Int? {
        if (image.kind == ImageEntry.Kind.GUEST_OS || image.plaintextRole != null) return 1
        return when (image.capability) {
            PlaintextExposure.Capability.PROCESS_ACCESS -> 2
            PlaintextExposure.Capability.DEVICE_PRIVILEGE -> 3
            PlaintextExposure.Capability.LOG_ACCESS -> 4
            PlaintextExposure.Capability.PROOF_ACCESS -> 5
            null -> null
        }
    }
    fun capsuleLabel(image: ImageEntry): String? {
        if (image.kind == ImageEntry.Kind.GUEST_OS || image.plaintextRole != null) return "sees your message"
        return image.capability?.capsule
    }
    /** The quiet line under an image whose build proof was checked with older Sigstore keys. The expert view's alone; no colour and no verdict reads it. */
    fun keysNote(image: ImageEntry, rung: TrustRung): String? = ai.teemoon.confidential.SigstoreKeysDraftCopy.OLDER.takeIf { image.usedOlderKeys && rung == TrustRung.EXPERT }
    fun capNote(image: ImageEntry): String? {
        if (image.kind == ImageEntry.Kind.GUEST_OS) return ai.teemoon.confidential.GuestOSDraftCopy.SEES_MEMORY
        return when (image.plaintextRole) {
            PlaintextExposure.Role.E2EE_TERMINATOR -> "decrypts your request sealed to the model key."
            PlaintextExposure.Role.MODEL_SERVER -> "runs the model over your plaintext tokens."
            null -> null
        }
    }
    fun egress(tier: Int?): String = when (tier) { 1 -> "plaintext egress"; 2 -> "process-access egress"; 3 -> "metrics egress"; 4 -> "log-forwarding egress"; 5 -> "proof-access egress"; else -> "" }

    /** RecipeCardView's verdict line and scope caption. */
    /**
     * [row]: how a mismatch is worded (backlog #108 round 4, kit sendgate 0.9.11): by ConfidentialSession.blockFraming, the ONE value the ask,
     * the chip, the hero and the refusal read, and as its own row when the mismatch is known from before. Round 3 chose it by the log's
     * binding, which while the read scope was in flight said "that log isn't confirmed by hardware" beside surfaces that said "still
     * checking" (Android audit round 3, L1). The default row is the failed one. A recipe over 512 KB reads "too large to check", never
     * "source unreachable … (transient)": the source was reached and the state is permanent (audit L6). The words are the session's
     * ([ai.teemoon.confidential.TrustScopeText.UnboundRunning], DRAFT).
     */
    fun recipeVerdict(verification: ModelLayerVerification?, tagPinnedCount: Int, row: ai.teemoon.confidential.RecipeRow = ai.teemoon.confidential.RecipeRow(),
                      /** The tick stands only on a log whose quote does. */ proof: CardProof = CardProof()): String? = when (verification) {
        ModelLayerVerification.VERIFIED -> (if (tagPinnedCount == 0) "verified on this device" else "recipe file verified on this device") + if (proof.actionLog) " ✓" else ""
        ModelLayerVerification.HASH_MISMATCH -> row.mismatchText
        ModelLayerVerification.FETCH_FAILED -> "source unreachable — could not verify (transient)"
        ModelLayerVerification.TOO_LARGE -> ai.teemoon.confidential.TrustScopeText.UnboundRunning.RECIPE_TOO_LARGE
        null -> null
    }
    fun recipeScopeCaption(verification: ModelLayerVerification?, images: List<ImageEntry>): String? {
        val tagged = images.filter { it.kind == ImageEntry.Kind.TAG_PINNED }
        if (verification != ModelLayerVerification.VERIFIED || tagged.isEmpty() || images.isEmpty()) return null
        val names = tagged.joinToString(", ") { it.name.substringAfterLast('/') }
        val pinned = images.size - tagged.size
        val pronoun = if (tagged.size == 1) "its" else "their"; val rows = if (tagged.size == 1) "its row" else "their rows"
        return "names $pinned of ${images.size} images by content digest — ${tagged.size} ($names) by tag only: $pronoun running bytes can change without changing the hash verified above. see $rows."
    }
    fun handlesMessage(image: ImageEntry) = image.plaintextRole != null || image.kind == ImageEntry.Kind.LOCAL
    /** A tag-pinned sidecar with no capability and no plaintext role is named, not individually shown. */
    fun collapsible(image: ImageEntry) = image.kind == ImageEntry.Kind.TAG_PINNED && image.capability == null && image.plaintextRole == null
}

/** proofText: backtick tokens render monospace and primary, the prose secondary. */
fun proofText(detail: String, tokenColor: Color, proseColor: Color): AnnotatedString = buildAnnotatedString {
    detail.split("`").forEachIndexed { i, seg ->
        if (i % 2 == 0) withStyle(SpanStyle(color = proseColor)) { append(seg) }
        else withStyle(SpanStyle(color = tokenColor, fontFamily = FontFamily.Monospace)) { append(seg) }
    }
}

// MARK: - Views

// iOS text styles at their point sizes: caption2 11, caption 12, footnote 13 — the Theme's label/body scale carries them
private val caption2 @Composable get() = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp)
private val captionStyle @Composable get() = MaterialTheme.typography.labelSmall
private val footnote @Composable get() = MaterialTheme.typography.bodySmall
@Composable private fun caption(text: String, color: Color = TeemoonColors.secondaryLabel) = Text(text, style = caption2, color = color)
@Composable private fun ProofText(detail: String, style: TextStyle = caption2) = Text(proofText(detail, TeemoonColors.label, TeemoonColors.secondaryLabel), style = style)
/** A Link: the title (underlined) and arrow.up.right, caption2 medium, in the link accent unless a register says otherwise. */
@Composable private fun LinkText(title: String, url: String, color: Color = TeemoonColors.link, leading: (@Composable () -> Unit)? = null) {
    val uri = LocalUriHandler.current
    Row(Modifier.clickable { uri.openUri(url) }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        leading?.invoke(); Text(title, style = caption2.copy(fontWeight = FontWeight.Medium, textDecoration = LinkUnderline), color = color); ArrowUpRightGlyph(color, 10.dp)
    }
}
/**
 * A run of links that WRAPS: each link stays whole and the next one starts a new line when it doesn't fit. A Row gave
 * the last link whatever width was left — "audit · private" ran a letter a line under each sglang image and stretched
 * the block a screen tall (the maintainer's Pixel, default text, 2026-11-01; 3917 too).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable internal fun LinkFlow(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }

/**
 * Every colour the expert rows draw (the audit block, the exposure caption), one place, so ExpertColoursContrastTest reads
 * what the screen draws: text at 4.5:1 and glyphs at 3:1 on the evidence card, light and dark.
 *
 * The maintainer's pick "B" (q14, pm 2026-11-29; the planning notes "trust/expert screen"): the verdict is an INK word after a
 * dot in its trust hue (pass = ok green, qualified = warning, leaks and compromisable = red, inconclusive and unknown = ink2) —
 * no filled badge, so no off-palette teal (2.22:1) and no hue as text; the exposure is a plain ink2 caption, not a green
 * capsule (green reads as good); the audit is a borderless row under a hairline with a chevron, not a peach card with an
 * orange arrow (the accent on a non-action surface).
 */
object ExpertColours {
    /** The verdict class's trust hue, for its dot. */
    fun role(p: TeemoonPalette, c: AuditVerdictClass?): Color = when (c) { AuditVerdictClass.PRIVATE_REVIEW -> p.green; AuditVerdictClass.QUALIFIED_PASS -> p.orange
        AuditVerdictClass.LEAKS, AuditVerdictClass.COMPROMISABLE -> p.red; else -> p.secondaryLabel }
    fun verdictText(p: TeemoonPalette, @Suppress("UNUSED_PARAMETER") c: AuditVerdictClass?): Color = p.label
    fun verdictDot(p: TeemoonPalette, c: AuditVerdictClass?): Color? = role(p, c)
    fun exposureText(p: TeemoonPalette): Color = p.secondaryLabel
    fun exposureGlyph(p: TeemoonPalette): Color = p.secondaryLabel
    fun auditGlyph(p: TeemoonPalette): Color = p.secondaryLabel
    fun auditTrailing(p: TeemoonPalette): Color = p.tertiaryLabel
    /** The evidence card these sit on: white, the elevated #2C2C2E. */
    fun card(p: TeemoonPalette): Color = if (p.dark) Color(0xFF2C2C2E) else Color.White
}

/**
 * A capsule tag: caption2, 6×2 padding, a soft fill of its colour. Every capsule sits on a grouped card (a chats-list row, a
 * trust evidence card); the text is [CapsuleInk.ink] over the theme's capsule surfaces ([CapsuleInk.cards]) and the card it
 * is drawn on — the hue re-solved in lightness only where a composited fill needs it (nap cat dark's exposure badge read
 * 4.14:1 as the bare #FF9F0A; mochi dark's 4.49 at a 4.52 solve).
 */
/** The capsule's tone and ink here ([CapsuleInk.drawn]): over the theme's capsule surfaces, and the grouped card this place draws. */
@Composable private fun capsuleDrawn(tone: CapsuleTone, alpha: Float): CapsuleInk.Drawn {
    val picked = LocalTheme.current; val palette = TeemoonColors.palette
    val trust = LocalOnTrustSurface.current; val card = TeemoonColors.groupedCard
    return androidx.compose.runtime.remember(tone, picked, palette, trust, card, alpha) { CapsuleInk.drawn(tone, picked, palette, trust, card, alpha) }
}
@Composable internal fun CapsuleTag(text: String, tone: CapsuleTone, fillAlpha: Float = CapsuleInk.FILL_ALPHA, weight: FontWeight = FontWeight.Medium, leading: (@Composable () -> Unit)? = null) {
    val drawn = capsuleDrawn(tone, fillAlpha)
    Row(Modifier.clip(CircleShape).background(drawn.tone.copy(alpha = fillAlpha)).padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        leading?.invoke(); Text(text, style = caption2.copy(fontWeight = weight), color = drawn.ink)
    }
}
/** A chip that states a fact and claims nothing: grey on the fill. */
@Composable private fun QuietTag(text: String, weight: FontWeight = FontWeight.Normal) =
    Text(text, style = caption2.copy(fontWeight = weight), color = TeemoonColors.secondaryLabel, modifier = Modifier.clip(CircleShape).background(TeemoonColors.fill).padding(horizontal = 6.dp, vertical = 2.dp))
@Composable private fun SubHeader(text: String, color: Color = TeemoonColors.secondaryLabel) = Text(text.uppercase(), style = caption2.copy(fontWeight = FontWeight.SemiBold), color = color, modifier = Modifier.padding(top = 2.dp))

// The SF glyphs this screen speaks in, drawn (no symbol font here): the seal, the octagon, the triangle, the magnifier over a
// page, the shipping box, the recipe list, and the tier glyphs (eye / cpu / memorychip / doc.text).
@Composable private fun SealGlyph(color: Color, ok: Boolean, sizeDp: Dp = 12.dp) = Canvas(Modifier.size(sizeDp)) {
    val r = size.minDimension / 2; val c = center
    val path = Path()
    for (i in 0 until 16) { val a = i * (Math.PI / 8); val rr = if (i % 2 == 0) r else r * 0.82f; val x = c.x + (rr * Math.cos(a)).toFloat(); val y = c.y + (rr * Math.sin(a)).toFloat(); if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
    path.close(); drawPath(path, color)
    val s = size.minDimension * 0.11f; val cap = StrokeCap.Round; val ink = Color.Black.copy(alpha = 0.85f)
    if (ok) { drawLine(ink, Offset(c.x - r * 0.35f, c.y), Offset(c.x - r * 0.08f, c.y + r * 0.3f), s, cap); drawLine(ink, Offset(c.x - r * 0.08f, c.y + r * 0.3f), Offset(c.x + r * 0.4f, c.y - r * 0.3f), s, cap) }
    else { drawLine(ink, Offset(c.x - r * 0.3f, c.y - r * 0.3f), Offset(c.x + r * 0.3f, c.y + r * 0.3f), s, cap); drawLine(ink, Offset(c.x + r * 0.3f, c.y - r * 0.3f), Offset(c.x - r * 0.3f, c.y + r * 0.3f), s, cap) }
}
@Composable internal fun TriangleGlyph(color: Color, sizeDp: Dp = 12.dp) = Canvas(Modifier.size(sizeDp)) {
    val w = size.width; val h = size.height
    val path = Path().apply { moveTo(w * 0.5f, h * 0.08f); lineTo(w * 0.96f, h * 0.9f); lineTo(w * 0.04f, h * 0.9f); close() }
    drawPath(path, color)
    val ink = Color.Black.copy(alpha = 0.85f); val s = w * 0.1f; val cap = StrokeCap.Round
    drawLine(ink, Offset(w * 0.5f, h * 0.38f), Offset(w * 0.5f, h * 0.64f), s, cap); drawCircle(ink, w * 0.06f, Offset(w * 0.5f, h * 0.78f))
}
@Composable private fun OctagonGlyph(color: Color, sizeDp: Dp = 12.dp) = Canvas(Modifier.size(sizeDp)) {
    val r = size.minDimension / 2; val c = center; val path = Path()
    for (i in 0 until 8) { val a = Math.PI / 8 + i * Math.PI / 4; val x = c.x + (r * Math.cos(a)).toFloat(); val y = c.y + (r * Math.sin(a)).toFloat(); if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
    path.close(); drawPath(path, color)
    val ink = Color.Black.copy(alpha = 0.85f); val s = r * 0.22f; val cap = StrokeCap.Round
    drawLine(ink, Offset(c.x - r * 0.35f, c.y - r * 0.35f), Offset(c.x + r * 0.35f, c.y + r * 0.35f), s, cap); drawLine(ink, Offset(c.x + r * 0.35f, c.y - r * 0.35f), Offset(c.x - r * 0.35f, c.y + r * 0.35f), s, cap)
}
@Composable private fun MagnifierDocGlyph(color: Color, sizeDp: Dp = 16.dp) = Canvas(Modifier.size(sizeDp)) {
    val w = size.width; val h = size.height; val s = w * 0.09f; val stroke = Stroke(s); val cap = StrokeCap.Round
    drawRoundRect(color, topLeft = Offset(w * 0.12f, h * 0.06f), size = Size(w * 0.56f, h * 0.76f), cornerRadius = CornerRadius(w * 0.08f), style = stroke)
    drawLine(color, Offset(w * 0.26f, h * 0.3f), Offset(w * 0.54f, h * 0.3f), s, cap); drawLine(color, Offset(w * 0.26f, h * 0.45f), Offset(w * 0.5f, h * 0.45f), s, cap)
    drawCircle(color, w * 0.17f, Offset(w * 0.66f, h * 0.66f), style = stroke); drawLine(color, Offset(w * 0.78f, h * 0.78f), Offset(w * 0.94f, h * 0.94f), s * 1.3f, cap)
}
@Composable private fun BoxGlyph(color: Color, sizeDp: Dp = 11.dp) = Canvas(Modifier.size(sizeDp)) {
    val w = size.width; val h = size.height; val s = w * 0.1f; val cap = StrokeCap.Round
    val p = Path().apply { moveTo(w * 0.5f, h * 0.06f); lineTo(w * 0.94f, h * 0.28f); lineTo(w * 0.94f, h * 0.72f); lineTo(w * 0.5f, h * 0.94f); lineTo(w * 0.06f, h * 0.72f); lineTo(w * 0.06f, h * 0.28f); close() }
    drawPath(p, color, style = Stroke(s)); drawLine(color, Offset(w * 0.06f, h * 0.28f), Offset(w * 0.5f, h * 0.5f), s, cap); drawLine(color, Offset(w * 0.94f, h * 0.28f), Offset(w * 0.5f, h * 0.5f), s, cap); drawLine(color, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.5f, h * 0.94f), s, cap)
}
@Composable private fun ListDocGlyph(color: Color, sizeDp: Dp = 12.dp) = Canvas(Modifier.size(sizeDp)) {
    val w = size.width; val h = size.height; val s = w * 0.09f; val cap = StrokeCap.Round
    drawRoundRect(color, topLeft = Offset(w * 0.14f, h * 0.06f), size = Size(w * 0.72f, h * 0.88f), cornerRadius = CornerRadius(w * 0.1f), style = Stroke(s))
    for (i in 0..2) { val y = h * (0.3f + i * 0.2f); drawCircle(color, w * 0.05f, Offset(w * 0.3f, y)); drawLine(color, Offset(w * 0.42f, y), Offset(w * 0.7f, y), s, cap) }
}
/** The tier glyph on the plaintext capsule: eye (sees), cpu (process access), memorychip (device privilege), doc.text (logs). */
@Composable private fun TierGlyph(tier: Int?, color: Color, sizeDp: Dp = 11.dp) {
    when (tier) {
        2, 5 -> Canvas(Modifier.size(sizeDp)) { val w = size.width; val h = size.height; val s = w * 0.1f; drawRoundRect(color, topLeft = Offset(w * 0.22f, h * 0.22f), size = Size(w * 0.56f, h * 0.56f), cornerRadius = CornerRadius(w * 0.08f), style = Stroke(s)); for (f in listOf(0.35f, 0.5f, 0.65f)) { drawLine(color, Offset(w * f, h * 0.06f), Offset(w * f, h * 0.22f), s); drawLine(color, Offset(w * f, h * 0.78f), Offset(w * f, h * 0.94f), s); drawLine(color, Offset(w * 0.06f, h * f), Offset(w * 0.22f, h * f), s); drawLine(color, Offset(w * 0.78f, h * f), Offset(w * 0.94f, h * f), s) } }
        3 -> Canvas(Modifier.size(sizeDp)) { val w = size.width; val h = size.height; val s = w * 0.1f; drawRoundRect(color, topLeft = Offset(w * 0.1f, h * 0.28f), size = Size(w * 0.8f, h * 0.44f), cornerRadius = CornerRadius(w * 0.08f), style = Stroke(s)); for (f in listOf(0.28f, 0.44f, 0.6f, 0.76f)) drawLine(color, Offset(w * f, h * 0.72f), Offset(w * f, h * 0.9f), s) }
        4 -> Canvas(Modifier.size(sizeDp)) { val w = size.width; val h = size.height; val s = w * 0.1f; val cap = StrokeCap.Round; drawRoundRect(color, topLeft = Offset(w * 0.16f, h * 0.06f), size = Size(w * 0.68f, h * 0.88f), cornerRadius = CornerRadius(w * 0.1f), style = Stroke(s)); for (i in 0..2) { val y = h * (0.32f + i * 0.18f); drawLine(color, Offset(w * 0.32f, y), Offset(w * 0.68f, y), s, cap) } }
        else -> EyeGlyph(open = true, tint = color, sizeDp = sizeDp)
    }
}
@Composable private fun CircleMark(ok: Boolean, color: Color, sizeDp: Dp = 13.dp) = Canvas(Modifier.size(sizeDp)) {
    val r = size.minDimension / 2; val c = center; val s = r * 0.18f; val cap = StrokeCap.Round
    drawCircle(color, r - s / 2, c, style = Stroke(s))
    if (ok) { drawLine(color, Offset(c.x - r * 0.4f, c.y), Offset(c.x - r * 0.1f, c.y + r * 0.32f), s, cap); drawLine(color, Offset(c.x - r * 0.1f, c.y + r * 0.32f), Offset(c.x + r * 0.42f, c.y - r * 0.32f), s, cap) }
    else { drawLine(color, Offset(c.x, c.y - r * 0.45f), Offset(c.x, c.y + r * 0.1f), s, cap); drawCircle(color, s * 0.7f, Offset(c.x, c.y + r * 0.42f)) }
}

/** ValuePill: a truncated monospaced value on the tertiary fill, its full form one tap away (doc.on.doc → a green check for 1.4 s). */
@Composable
fun ValuePill(value: String, fullValue: String? = null, onCopy: (String) -> Unit = {}) {
    var copied by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Row(Modifier.clip(ContinuousCornerShape(8.dp)).background(TeemoonColors.fill).clickable { onCopy(fullValue ?: value); copied = true; scope.launch { delay(1_400); copied = false } }.padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(value, style = captionStyle.copy(fontFamily = FontFamily.Monospace), color = TeemoonColors.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (copied) Text("✓", style = caption2, color = TeemoonColors.verified) else CopyGlyph(TeemoonColors.secondaryLabel, 12.dp)
    }
}

@Composable
fun EvidenceCard(title: String, subtitle: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().floatingSurface(themeCorners(CardRadii.trustCard(LocalLightStyle.current)), TeemoonColors.groupedCard, card = true).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall); if (subtitle.isNotEmpty()) caption(subtitle); content()
    }
}

/** A check's mark: a row's, and the failed check's card. */
@Composable
internal fun EvidenceMark(state: StepState) {
    // the ✓/✕ are text and grow with the reader's text size: the mark's column grows with them, or at 200% the mark ran
    // into its label (A6 screen check, pm 2026-11-06)
    val markW = 16.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
    when (state) {
        // iOS EvidenceRow: `.live, .pending, .none` are a small ProgressView. A green dot read as a pass while the
        // check was still in flight (T1 goldens, 2026-11-06).
        StepState.LIVE, StepState.PENDING ->
            androidx.compose.foundation.layout.Box(Modifier.width(markW).padding(top = 3.dp)) { SpokeSpinner(TeemoonColors.secondaryLabel, Modifier.size(14.dp)) }
        StepState.DONE -> Text("✓", color = TrustTone.OK.color(), modifier = Modifier.width(markW))
        StepState.STUCK -> Text("✕", color = TrustTone.FAILED.color(), modifier = Modifier.width(markW))
        // couldn't check (an outage): orange, never the red of evidence (trust-unchecked-glyph, the maintainer 2026-11-06)
        StepState.UNCHECKED -> androidx.compose.foundation.layout.Box(Modifier.width(markW).padding(top = 2.dp)) { TriangleGlyph(TeemoonColors.warningMark) }
    }
}

@Composable
fun EvidenceRowView(item: EvidenceItem, onCopy: (String) -> Unit = {}, onJump: (ai.teemoon.confidential.NearHome) -> Unit = {}) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        EvidenceMark(item.state)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { Text(item.label, style = MaterialTheme.typography.bodyMedium); ProofText(item.detail, captionStyle)
            item.line?.let { Text(ai.teemoon.confidential.NearFailureText.clean(it), style = captionStyle, color = TeemoonColors.secondaryLabel) }
            if (item.errors.isNotEmpty()) NearFailureRows(item.errors, onCopy, item.detail)
            item.jump?.let { home -> Text("${home.title} ↑", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium, textDecoration = LinkUnderline), color = TeemoonColors.link, modifier = Modifier.padding(top = 2.dp).clickable { onJump(home) }) }
            if (item.notices.isNotEmpty()) IntelNoticeLinks(item.notices)
        }
    }
}

/** Each error's code in the value pill, whose copy button yields the whole error, over its details. A plain Text: the words may be a server's. */
@Composable
internal fun NearFailureRows(errors: List<ai.teemoon.confidential.NearFailureEntry>, onCopy: (String) -> Unit, /** What stands above them, never said twice. */ said: String = "") {
    errors.forEach { e ->
        Column(Modifier.padding(top = 4.dp).testTag("trust.error"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ValuePill(e.pill, e.copied, onCopy)
            if (e.detail.isNotEmpty() && e.detail != ai.teemoon.confidential.NearFailureText.clean(said)) Text(e.detail, style = captionStyle, color = TeemoonColors.secondaryLabel)
        }
    }
}

/** A section's error in place of its general text: the mark, the sentence, the check's own line, and each error. */
@Composable
internal fun SectionErrorView(error: ai.teemoon.confidential.SectionError, onCopy: (String) -> Unit) {
    fun clean(text: String) = ai.teemoon.confidential.NearFailureText.clean(text)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        EvidenceMark(error.state)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(clean(error.sentence), style = captionStyle, color = TeemoonColors.label)
            error.line?.let { Text(clean(it), style = captionStyle, color = TeemoonColors.secondaryLabel) }
            NearFailureRows(error.entries, onCopy, error.sentence)
        }
    }
}

/** Intel's notices on a quote that passed: a link to Intel's own page, or plain text for an id that isn't shaped like Intel's. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun IntelNoticeLinks(notices: List<ai.teemoon.confidential.IntelNotice>) {
    Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(ai.teemoon.confidential.NearFailureCopy.NOTICES, style = captionStyle, color = TeemoonColors.secondaryLabel)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            notices.forEach { n -> if (n.url != null) LinkLine(n.id, n.url) else Text(n.id, style = caption2, color = TeemoonColors.secondaryLabel) }
        }
    }
}

/**
 * FableAuditBlock: a point-in-time source review of this exact build, in a distinct ORANGE register (a human review,
 * not a green attestation check). The reviewer's conclusion replaces the fixed subtitle — boilerplate must never
 * outrank the verdict — clipped to three lines; the class badge survives any truncation. nil ⇒ neutral copy, never reassurance.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun FableAuditBlock(url: String, title: String, subtitle: String, verdict: String?, verdictClass: AuditVerdictClass?) {
    val uri = LocalUriHandler.current
    val p = TeemoonColors.palette
    // a borderless row under a hairline (q14 "B"), opening the review
    Row(Modifier.fillMaxWidth().padding(top = 3.dp).drawBehind { drawLine(p.separator, androidx.compose.ui.geometry.Offset(0f, 0f), androidx.compose.ui.geometry.Offset(size.width, 0f), 1f) }
        .clickable { uri.openUri(url) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        MagnifierDocGlyph(ExpertColours.auditGlyph(p))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            // A FlowRow, not a Row: the badge goes under the title when both don't fit. In a Row the title took the width
            // first and the badge was squeezed to a letter a line at large text (the maintainer, Pixel, 2026-11-01; in 3917 too).
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = captionStyle.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.label, modifier = Modifier.align(Alignment.CenterVertically))
                verdictClass?.let { c -> Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(ExpertColours.verdictDot(p, c)!!))
                    Text(c.label, style = caption2.copy(fontWeight = FontWeight.SemiBold), color = ExpertColours.verdictText(p, c), maxLines = 1)
                } }
            }
            if (verdict != null) Text(MarkdownInline.annotate(verdict), style = caption2, color = TeemoonColors.label, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            else FableAuditCopy.withoutVerdict(subtitle).let { (sub, note) -> sub?.let { caption(it) }; Text(note, style = caption2, color = TeemoonColors.secondaryLabel, modifier = Modifier.padding(top = 2.dp)) }
        }
        androidx.compose.material3.Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = ExpertColours.auditTrailing(p), modifier = Modifier.size(18.dp))
    }
}

/** The review block's lines when the index records no verdict for the page (pm audit-index sweep #4f). */
internal object FableAuditCopy {
    const val VERDICT_NOT_RECORDED = "verdict not recorded — open the fable miniaudit"
    /** (subtitle shown, the note under it): no "reviewed" claim without a verdict (trust-audit-links-gated, the maintainer 2026-11-06). */
    fun withoutVerdict(@Suppress("UNUSED_PARAMETER") subtitle: String): Pair<String?, String> = null to VERDICT_NOT_RECORDED
}

/** NodeEgressSection: the machine-read findings unioned and severity-sorted — live first, latent second, informational behind a disclosure. */
@Composable
fun NodeEgressSection(findings: List<NodeFinding>) {
    val split = splitNodeFindings(findings)
    val sources = findings.map { it.source }.toSet().size
    var showInfo by remember { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    @Composable fun severityColor(severity: String): Color = when (severity) { "critical" -> TeemoonColors.red; "high" -> TeemoonColors.orange; "medium" -> if (TeemoonColors.palette.dark) Color(0xFFFFD60A) else Color(0xFFB08700); "low" -> TeemoonColors.blue; else -> TeemoonColors.gray }
    @Composable fun row(f: NodeFinding) = Row(Modifier.fillMaxWidth().clickable { uri.openUri(f.url) }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        val color = severityColor(f.severity)
        // Outlined, not filled: the filled register belongs to the verdict badge — one card never shouts twice.
        Box(Modifier.widthIn(min = 40.dp).border(0.8.dp, color, ContinuousCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.5.dp), contentAlignment = Alignment.Center) {
            Text((if (f.severity == "medium") "med" else f.severity).uppercase(), style = caption2.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 9.sp), color = color)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(f.title, style = captionStyle, color = TeemoonColors.label)
            Text(f.qualifier?.let { "${f.source} · $it" } ?: f.source, style = caption2.copy(fontFamily = FontFamily.Monospace), color = TeemoonColors.secondaryLabel)
        }
        ArrowUpRightGlyph(TeemoonColors.tertiaryLabel, 10.dp)
    }
    Column(Modifier.fillMaxWidth().padding(top = 3.dp).border(0.5.dp, TeemoonColors.separator, themeCorners(10.dp)).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("plaintext egress · this node", style = captionStyle.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.label)
            caption("what ${if (sources == 1) "the published fable miniaudit" else "the $sources published fable miniaudits"} found at this attestation's exact identities — live at deployed flags first.")
        }
        if (split.live.isNotEmpty()) { SubHeader("live at deployed flags", TeemoonColors.red); split.live.forEach { row(it) } }
        if (split.latent.isNotEmpty()) { SubHeader("latent — off, armed, or opt-in"); split.latent.forEach { row(it) } }
        if (split.info.isNotEmpty()) {
            Row(Modifier.clickable { showInfo = !showInfo }, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${split.info.size} informational finding${if (split.info.size == 1) "" else "s"}", style = caption2, color = TeemoonColors.secondaryLabel)
                Text(if (showInfo) "▾" else "▸", style = caption2, color = TeemoonColors.secondaryLabel)
            }
            if (showInfo) Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { split.info.forEach { row(it) } }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ImageRowView(image: ImageEntry, rung: TrustRung, audit: AuditIndex = AuditIndex.shared, onCopy: (String) -> Unit = {},
                 /** Trust scope's word on this image's value, e.g. " · reported in the quote" for the guest OS. */
                 valueSuffix: String = "",
                 /** Trust scope's line for this image, e.g. the compose manager's running digest. */
                 scopeLine: TrustScopeLine? = null, reviewLine: TrustScopeLine? = null, proof: CardProof = CardProof()) {
    val expert = rung == TrustRung.EXPERT
    val tier = ImageRowPresentation.tier(image)
    val unverified = image.kind == ImageEntry.Kind.UNVERIFIED; val tagPinned = image.kind == ImageEntry.Kind.TAG_PINNED; val uncheckable = tagPinned || image.kind == ImageEntry.Kind.UNREAD_FILE
    Column(Modifier.fillMaxWidth().padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        // A FlowRow: the provenance chip goes under the name when both don't fit, instead of squeezing the name to a few
        // letters (large text, the maintainer 2026-11-01). The name wraps, breaking after "/" and before "@" — never cut mid-word
        // ("nearaidev/compose-mana…" at 200%: A6 screen check, pm 2026-11-06).
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(ImageRowPresentation.breakable(image.name), style = footnote.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium), color = TeemoonColors.label, modifier = Modifier.align(Alignment.CenterVertically))
            // The provenance-tier chip beside the name: a red `unverified` always shows; a tag-pinned row's chip is ORANGE
            // (cannot-check — a tag pins no bytes), never red (red = positive evidence of tamper).
            if (image.kind != ImageEntry.Kind.LOCAL) {
                val color = if (unverified) TeemoonColors.red else if (uncheckable) TeemoonColors.orange else TeemoonColors.secondaryLabel
                if (unverified || uncheckable) CapsuleTag(image.kind.label, if (unverified) CapsuleTone.DANGER else CapsuleTone.WARNING, weight = FontWeight.Normal)
                else QuietTag(image.kind.label)
            }
        }
        // Green plaintext-tier capsule — one soft teeVerified register at every tier: these facts are the design working, not warnings.
        // the exposure, a plain ink2 caption with its glyph (q14 "B"): what the image can see is a fact, not a good sign
        ImageRowPresentation.capsuleLabel(image)?.let { label -> val p = TeemoonColors.palette
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                TierGlyph(tier, ExpertColours.exposureGlyph(p)); Text(label, style = caption2, color = ExpertColours.exposureText(p)) } }
        ImageRowPresentation.capNote(image)?.let { caption(it) }
        if (expert && tier != null) image.auditURL?.let { url ->
            if (image.kind == ImageEntry.Kind.GUEST_OS) FableAuditBlock(url, "fable miniaudit · guest OS", "image + disk-encryption posture audited · this measurement", audit.verdict(url), audit.verdictClass(url))
            else FableAuditBlock(url, "fable miniaudit", "source audited for ${ImageRowPresentation.egress(tier)} · this exact build", audit.verdict(url), audit.verdictClass(url))
        }
        // The tag of a tag-pinned image — PLAIN secondary text, never a ValuePill: a tag is a name, not a content hash.
        if (tagPinned) image.tag?.let { caption("tag $it — a name, not a content hash") }
        // Register matches the claim: red = tamper evidence, ORANGE = structurally uncheckable, secondary = plain fact.
        image.note?.let { Text(it, style = captionStyle, color = if (unverified) TeemoonColors.red else if (uncheckable) TeemoonColors.orange else TeemoonColors.secondaryLabel) }
        ImageRowPresentation.keysNote(image, rung)?.let { caption(it, TeemoonColors.secondaryLabel) }
        if (expert) image.digest?.let { ValuePill(it, image.digestFull, onCopy) }
        // its own line, not inside the pill: the pill is one line and ellipsizes, which cut the suffix off
        if (expert && valueSuffix.isNotEmpty()) Text(valueSuffix.removePrefix(" · "), style = caption2.copy(fontWeight = FontWeight.SemiBold), color = if (proof.quote) TeemoonColors.verified else TeemoonColors.secondaryLabel)
        scopeLine?.let { TrustScopeLineView(it) }
        reviewLine?.let { TrustScopeLineView(it) }
        if (image.kind == ImageEntry.Kind.GUEST_OS) {
            // A recorded, out-of-band digest match — a muted source link, never a peer of the orange provenance links; NOT
            // recorded → an amber caution that states what is true and does not claim "doesn't match latest".
            val src = GuestOSProvenance.source(image.digestFull ?: "", image.osMeasured)
            if (src != null) Column(Modifier.padding(top = 1.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (expert) LinkText("${src.tag} · ${src.commit.take(7)}", src.releaseURL, color = TeemoonColors.secondaryLabel, leading = { BoxGlyph(TeemoonColors.secondaryLabel) })
                caption(ai.teemoon.confidential.GuestOSDraftCopy.RECORDED_MATCH, TeemoonColors.secondaryLabel)
            } else Row(Modifier.padding(top = 1.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Top) {
                TriangleGlyph(TeemoonColors.warningMark, 11.dp)
                Text(GuestOSDraftCopy.UNMATCHED_CAUTION, style = caption2, color = TeemoonColors.orange)
            }
        }
        // What the attested launch config forbids, live-parsed from the hash-verified inner compose — the soft verified register.
        if (expert && image.configLines.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(top = 2.dp).clip(themeCorners(10.dp)).background((if (proof.actionLog) TeemoonColors.verified else TeemoonColors.secondaryLabel).copy(alpha = 0.06f)).padding(10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            SubHeader("in the attested compose")
            image.configLines.forEach { line ->
                val holds = line.state == MeasuredConfig.Line.State.HOLDS
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.width(16.dp), contentAlignment = Alignment.Center) { if (holds && !proof.actionLog) Text("–", style = caption2, color = TeemoonColors.secondaryLabel) else CircleMark(ok = holds, color = if (holds) TeemoonColors.verified else TeemoonColors.orange) }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(line.title, style = captionStyle.copy(fontWeight = FontWeight.Medium), color = TeemoonColors.label); ProofText(line.detail)
                        if (line.links.isNotEmpty()) LinkFlow(Modifier.padding(top = 1.dp)) { line.links.forEach { LinkText(it.title, it.url) } }
                    }
                }
            }
        }
        // Caveated upstream-project pointer: a MUTED affordance in its own register — never one of the provenance links.
        if (expert) image.projectPointer?.let { pp -> Column(Modifier.padding(top = 1.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) { LinkText("upstream · ${pp.name}", pp.url, color = TeemoonColors.secondaryLabel, leading = { BoxGlyph(TeemoonColors.secondaryLabel) }); caption(pp.status) } }
        if (expert && image.links.isNotEmpty()) LinkFlow { image.links.forEach { LinkText(it.title, it.url) } }
    }
}

/** An ABSENCE, surfaced (orange) rather than collapsing to a benign flat list: the seam's load-bearing check has nothing to check. */
@Composable
fun NoActionLogNotice() = Row(Modifier.fillMaxWidth().clip(themeCorners(12.dp)).background(TeemoonColors.orange.copy(alpha = 0.08f)).border(1.dp, TeemoonColors.orange.copy(alpha = 0.35f), RoundedCornerShape(12.dp)).padding(11.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
    TriangleGlyph(TeemoonColors.warningMark)
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("recipe not verifiable", style = footnote.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.label)
        caption(ai.teemoon.confidential.TrustScopeText.NO_ACTION_LOG_DETAIL)
    }
}

/** The trust seam: a dashed rule with a centred caption — everything below it is pinned by the action log, "signed" once (a) binds it. */
@Composable
fun TrustSeamDivider(signed: Boolean = true) = Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    val tertiary = TeemoonColors.tertiaryLabel
    val rule: @Composable RowScope.() -> Unit = { Canvas(Modifier.weight(1f).height(1.dp)) { drawLine(tertiary, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))) } }
    // Wraps, centred, never one fixed line: at the largest text sizes it is wider than the phone (iOS).
    rule(); Text("pinned by the ${if (signed) "signed " else ""}action log", style = caption2, color = TeemoonColors.secondaryLabel, textAlign = TextAlign.Center); rule()
}

/**
 * The recipe card: the action-log-pinned engine + proxy in a bordered box whose header carries the pinned file_sha256,
 * the yaml source link and the on-device verdict — green verified, the whole card RED on a hash mismatch (never a quiet
 * dropped row), orange when the source was unreachable, a spinner while pending.
 */
@Composable
fun RecipeCardView(recipe: EnclaveGroup.RecipeCard, images: List<ImageEntry>, rung: TrustRung, audit: AuditIndex = AuditIndex.shared, onCopy: (String) -> Unit = {},
                   /** Trust scope for this record: (a) on top of the card, (c) below its rows. */
                   scope: NearTrustScope? = null, proof: CardProof = CardProof()) {
    val expert = rung == TrustRung.EXPERT
    val isFailure = recipe.verification == ModelLayerVerification.HASH_MISMATCH
    val tint = when (recipe.verification) { ModelLayerVerification.VERIFIED -> if (proof.actionLog) TeemoonColors.verified else TeemoonColors.secondaryLabel; ModelLayerVerification.HASH_MISMATCH -> TeemoonColors.red; ModelLayerVerification.FETCH_FAILED, ModelLayerVerification.TOO_LARGE -> TeemoonColors.orange; null -> TeemoonColors.secondaryLabel }
    val tagPinned = images.count { it.kind == ImageEntry.Kind.TAG_PINNED }
    Column(Modifier.fillMaxWidth().clip(themeCorners(12.dp)).background(tint.copy(alpha = if (isFailure) 0.08f else 0.05f)).border(if (isFailure) 1.5.dp else 1.dp, tint.copy(alpha = if (isFailure) 0.9f else 0.35f), RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // header
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { ListDocGlyph(TeemoonColors.secondaryLabel); Text("the running recipe", style = footnote.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.label) }
            // (a), the card's first line (near-trust-scope, iOS)
            TrustScopeText.actionLogLine(scope?.deployLogBinding, proof)?.let { TrustScopeLineView(it) }
            // near-trust-scope (the maintainer 2026-11-06): the log NAMES the images ("pinned"/"the exact" overclaimed); a tag names, it doesn't pin
            Text(MarkdownInline.annotate((if (tagPinned == 0) TrustScopeText.RECIPE_NAMES
                                          // before (a) binds the log it may not be called signed (near-trust-scope)
                                          else TrustScopeText.recipeDeclaresCaption(scope?.deployLogBinding)) + if (recipe.verification == ModelLayerVerification.VERIFIED) TrustScopeText.recipeChecked(DeviceNoun.BOUNDARY) else ""), style = caption2, color = TeemoonColors.secondaryLabel)
            val verdict = ImageRowPresentation.recipeVerdict(recipe.verification, tagPinned, recipe.row, proof)
            if (verdict != null) Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Top) {
                when (recipe.verification) { ModelLayerVerification.VERIFIED -> if (proof.actionLog) SealGlyph(tint, ok = true) else Text("–", style = caption2, color = tint); ModelLayerVerification.HASH_MISMATCH -> OctagonGlyph(tint); else -> TriangleGlyph(tint) }
                Text(verdict, style = caption2.copy(fontWeight = FontWeight.SemiBold), color = tint)
            } else Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(10.dp), color = TeemoonColors.secondaryLabel, strokeWidth = 1.5.dp); EllipsisText("verifying recipe…", style = caption2.copy(fontWeight = FontWeight.Medium), color = TeemoonColors.secondaryLabel)
            }
            ImageRowPresentation.recipeScopeCaption(recipe.verification, images)?.let { caption(it, TeemoonColors.orange) }
            if (expert) recipe.fileSHA?.takeIf { it.isNotEmpty() }?.let { ValuePill("file_sha256 ${it.take(12)}…", it, onCopy) }
            if (expert) recipe.yamlLink?.let { LinkText(it.title, it.url) }
            if (expert) recipe.auditURL?.let { FableAuditBlock(it, "fable miniaudit · recipe", "launch flags, logging & egress audited · this exact file", audit.verdict(it), audit.verdictClass(it)) }
        }
        // Two labelled sub-sections INSIDE the one card, partitioned by DATA PATH — never by name. FAIL-SOFT: no handler identified ⇒ the flat list.
        val split = partitionRecipeRows(images, ImageRowPresentation::handlesMessage)
        if (split != null) {
            val (handlers, telemetry) = split
            SubHeader("handles your message")
            handlers.forEach { ScopedImageRow(it, rung, audit, onCopy, scope, proof) }
            if (telemetry.isNotEmpty()) {
                SubHeader("telemetry sidecars")
                caption(if (telemetry.any { it.kind == ImageEntry.Kind.TAG_PINNED }) "pinned by the same action log and verified the same way — except rows marked ‘pinned by tag’, which the action log names but cannot pin by content — not on your message’s path, but each runs with real privileges inside the enclave: see each row’s tag."
                        else "pinned by the same action log and verified the same way — not on your message’s path, but each runs with real privileges inside the enclave: see each row’s tag.", TeemoonColors.secondaryLabel)
                telemetry.filterNot(ImageRowPresentation::collapsible).forEach { ScopedImageRow(it, rung, audit, onCopy, scope, proof) }
                val collapsed = telemetry.filter(ImageRowPresentation::collapsible)
                if (collapsed.isNotEmpty()) caption("${collapsed.size} more pinned by tag only — not individually verifiable here: ${collapsed.joinToString(", ") { it.name }}", TeemoonColors.orange)
            }
        } else images.forEach { ScopedImageRow(it, rung, audit, onCopy, scope, proof) }
        // (c): what the action log names as running, after the image lists (near-trust-scope, iOS)
        scope?.let { TrustScopeText.runningRows(it, proof) }?.takeIf { it.isNotEmpty() }?.let { RunningNowSection(it, Modifier.padding(top = 4.dp)) }
        // A mismatch drops the inner compose, so the card can be image-less. Say so — an empty red card must not read as "nothing to see."
        if (images.isEmpty() && isFailure) caption("recipe contents unavailable — the fetched file didn’t match the pinned hash, so its images aren’t shown.")
    }
}

/** near.ai's start script on this machine ([EnclaveGroup.startScript]); nothing when its manifest has none. */
@Composable
private fun StartScriptRow(group: EnclaveGroup) = group.startScript?.let { Text(it, style = captionStyle, color = TeemoonColors.secondaryLabel) } ?: Unit

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun EnclaveGroupView(group: EnclaveGroup, rung: TrustRung, audit: AuditIndex = AuditIndex.shared, onCopy: (String) -> Unit = {},
                     /** Trust scope for the model enclave's record; the gateway has none. */
                     scope: NearTrustScope? = null,
                     /** Its check's own error, in place of what the group is when it passed. */
                     error: ai.teemoon.confidential.SectionError? = null,
                     /** The card's mark; null outside the trust page: the group's own reading of its quote. */
                     mark: CardMark? = null,
                     /** What rests on a quote that stands: the rest is grey, with no tick. */ proof: CardProof = CardProof()) {
    val expert = rung == TrustRung.EXPERT
    Column(Modifier.fillMaxWidth().floatingSurface(themeCorners(CardRadii.trustCard(LocalLightStyle.current)), TeemoonColors.groupedCard, card = true).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            // The role and its tag flow onto a second line before the verdict wraps: at 320 dp the three did not fit one
            // row, and "quote failed" (then the role) was squeezed to a letter a line (T6 goldens, 2026-11-06).
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(group.role, style = footnote.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.label, modifier = Modifier.align(Alignment.CenterVertically))
                if (group.primary) { if (proof.quote) CapsuleTag("primary · own quote", CapsuleTone.OK) else QuietTag("primary · own quote", FontWeight.Medium) }
            }
            // Tri-state: a FAILED quote must show a red counter-signal, not silently drop the seal. While Intel's verdict
            // is out the seal waits, as every pending check does (trust-pending-state: no green while pending).
            when (mark ?: CardMark.of(group.quoteVerified, group.quotePending, emptyList(), emptyList(), error)) {
                CardMark.PENDING -> SpokeSpinner(TeemoonColors.secondaryLabel, Modifier.size(12.dp))
                CardMark.PASSED -> SealGlyph(TeemoonColors.verified, ok = true)
                CardMark.FAILED -> SealGlyph(TeemoonColors.red, ok = false)
                CardMark.UNCHECKED -> TriangleGlyph(TeemoonColors.warningMark)
                CardMark.QUOTE_FAILED -> Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) { SealGlyph(TeemoonColors.red, ok = false); Text("quote failed", style = caption2.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.red, maxLines = 1, softWrap = false) }
                CardMark.NONE -> Unit
            }
        }
        if (error != null) SectionErrorView(error, onCopy) else ProofText(group.binding, captionStyle)
        // (b), directly under the binding text (near-trust-scope, iOS)
        if (group.primary) TrustScopeText.bootLogLine(scope?.bootLogReplay, proof)?.let { TrustScopeLineView(it) }
        group.deployment?.let { caption(it, TeemoonColors.secondaryLabel) }
        if (expert) group.mrConfig?.let { ValuePill("mr_config ${it.take(12)}…", it, onCopy) }
        // Recipe IA (model enclave only): the images split at a dashed trust seam. The seam + recipe are load-bearing — NEVER
        // silently dropped; only a genuine ABSENCE of any action-log pin gets the explicit "not verifiable" notice.
        val recipe = group.recipe
        if (recipe != null) {
            val measured = group.images.filter { !it.isRecipe }; val recipeImages = group.images.filter { it.isRecipe }
            measured.forEach { ScopedImageRow(it, rung, audit, onCopy, scope, proof) }
            // the measured manifest's own script, beside the images it names and above the seam: a plain fact, no glyph, no hue
            StartScriptRow(group)
            if (measured.isNotEmpty()) TrustSeamDivider(signed = scope?.deployLogBinding == DeployLogBinding.Bound)
            if (recipeImages.isNotEmpty() || recipe.fileSHA != null || recipe.verification != null) RecipeCardView(recipe, recipeImages, rung, audit, onCopy, scope, proof) else NoActionLogNotice()
        } else { group.images.forEach { ScopedImageRow(it, rung, audit, onCopy, scope, proof) }; StartScriptRow(group) }
        // The one caption stating the counterpart of the role tags — rendered even (especially) when no image is tagged.
        group.plaintextCaption?.let { Text(it, style = captionStyle, color = TeemoonColors.secondaryLabel, modifier = Modifier.padding(top = 2.dp)) }
        if (group.images.any { it.configLines.isNotEmpty() }) caption(ai.teemoon.confidential.TrustScopeText.measuredBindingNote(scope?.deployLogBinding), TeemoonColors.secondaryLabel)
        group.measurementCaption?.let { Text(proofText(it, TeemoonColors.label, TeemoonColors.secondaryLabel), style = caption2) }
        if (expert && group.egressFindings.isNotEmpty()) NodeEgressSection(group.egressFindings)
        if (expert) group.configAuditURL?.let { FableAuditBlock(it, "fable miniaudit · deployment config", "allowed_envs, egress & telemetry audited · this measurement", audit.verdict(it), audit.verdictClass(it)) }
    }
}

/**
 * An image row with trust scope's words on it (iOS EnclaveGroupView.row (iOS v1.3.0)/711e006b): the guest OS's value
 * gains " · reported in the quote" when the boot log puts it there; the compose manager's row gains its running line, and
 * when another manager runs, the declared image stays shown but unlinked.
 */
@Composable
fun ScopedImageRow(image: ImageEntry, rung: TrustRung, audit: AuditIndex, onCopy: (String) -> Unit, scope: NearTrustScope?, proof: CardProof = CardProof()) {
    val isManager = image.name.endsWith("compose-manager")
    // a different running manager wears its own review, when the audits have one for its digest (iOS)
    ImageRowView(if (isManager) TrustScopeText.managerRow(image, scope?.composeManager) { audit.imageAuditURL("nearaidev/compose-manager", "sha256:$it") } else image, rung, audit, onCopy,
        valueSuffix = if (image.kind == ImageEntry.Kind.GUEST_OS) TrustScopeText.osImageSuffix(scope?.bootLogReplay) else "", proof = proof,
        scopeLine = if (isManager) TrustScopeText.composeManagerLine(scope?.composeManager, proof) else null,
        reviewLine = if (isManager) TrustScopeText.unreviewedManagerLine(scope?.composeManager) { audit.imageAuditURL("nearaidev/compose-manager", "sha256:$it") } else null)
}

/** One trust-scope line (iOS TrustScopeLineView): green when proven, orange when not checked, red when broken. */
@Composable
fun TrustScopeLineView(line: TrustScopeLine) {
    val tint = when (line.tone) {
        TrustScopeLine.Tone.PROVEN -> TeemoonColors.verified; TrustScopeLine.Tone.CAUTION -> TeemoonColors.orange
        TrustScopeLine.Tone.BROKEN -> TeemoonColors.red; TrustScopeLine.Tone.QUIET -> TeemoonColors.secondaryLabel
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Top) {
            when (line.tone) {
                TrustScopeLine.Tone.PROVEN -> SealGlyph(tint, ok = true); TrustScopeLine.Tone.CAUTION -> TriangleGlyph(tint)
                TrustScopeLine.Tone.BROKEN -> OctagonGlyph(tint); TrustScopeLine.Tone.QUIET -> Text("–", style = caption2, color = tint)
            }
            Text(line.text, style = caption2.copy(fontWeight = FontWeight.SemiBold), color = tint)
        }
        line.detail?.let { Text(it, style = caption2, color = TeemoonColors.secondaryLabel) }
    }
}

/** (c): what the action log names as running, one row per service, its file's check under it (iOS RunningNowSection). */
@Composable
fun RunningNowSection(rows: List<TrustScopeText.RunningRowText>, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(TrustScopeText.RUNNING_HEADER.uppercase(), style = caption2.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.secondaryLabel)
        rows.forEach { row ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(row.title, style = captionStyle.copy(fontFamily = FontFamily.Monospace), color = TeemoonColors.label)
                row.caption?.let { Text(it, style = caption2, color = TeemoonColors.secondaryLabel) }
                row.state?.let { TrustScopeLineView(it) }
                row.liveness?.let { TrustScopeLineView(it) }
            }
        }
        Text(TrustScopeText.RUNNING_FOOTER, style = caption2, color = TeemoonColors.secondaryLabel)
    }
}
