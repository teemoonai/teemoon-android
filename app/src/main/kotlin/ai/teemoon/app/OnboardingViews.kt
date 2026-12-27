// ports: teemoon/Views/Chat/FirstRunCardView.swift @ iOS port pending (1.3)
// ports: teemoon/Views/Chat/KeyFixCard.swift @ iOS port pending (1.3)
// ports: teemoon/Views/Chat/ChatView.swift @ iOS port pending (1.3) (#65: composerNotices' held-send line)
// ports: teemoon/Views/Settings/ProviderConnectionSection.swift @ iOS port pending (1.3) (#65: paste chip, B3 checklist, engine picker, 2c checklist)
//
// #65's chat-side and form-side pieces: layout over FirstRunCard, KeyFixModel, HeldSendMachine's line and the form's
// computer-setup state. No decisions here (docs/ARCHITECTURE.md's layering rule): every branch is the pure object's, every
// duration and haptic OnboardingMotion's. Built from the kit (DesignKit.kt): InsetGroup, InsetRow, InsetField, Capsule,
// PrimaryPill, GroupFooter, MoonGlyph. All copy is DRAFT and comes from the copy objects.
package ai.teemoon.app

import ai.teemoon.providers.KeyAddCopy
import ai.teemoon.providers.KeyFixModel
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One TalkBack sentence for a result (#65: "found 4 keys: …", "connected to ollama at …", "gemma 4 e2b is ready."),
 * through a polite live region: View.announceForAccessibility is deprecated. Null says nothing.
 */
@Composable
fun Announcer(text: String?) {
    if (text == null) return
    Box(Modifier.size(1.dp).semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite; contentDescription = text })
}

/**
 * A preview or a snapshot: draw the resting state, not the first frame of an entrance (Paparazzi draws the first frame;
 * LocalInspectionMode is not set there). Snapshots provide true; the app never does.
 */
val LocalOnboardingStill = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
internal fun onboardingStill(): Boolean = LocalOnboardingStill.current || androidx.compose.ui.platform.LocalInspectionMode.current

/** Plays one onboarding haptic, behind the settings' haptics switch. */
@Composable
fun rememberOnboardingHaptic(enabled: Boolean): (OnboardingMotion.Haptic?) -> Unit {
    val view = LocalView.current
    return remember(view, enabled) { { h -> if (enabled && h != null) view.performHapticFeedback(h.constant()) } }
}

// ── the held send's line (#65 4a, MOTION-first-run 3b/3c) ───────────────────────────────────────────────────────────

/** "sends when gemma is ready · 37%", a clock badge; "gemma is ready — sending", a check. The text rolls as it changes. */
@Composable
fun HeldSendLine(line: String, sending: Boolean, modifier: Modifier = Modifier) {
    val reduce = LocalReduceMotion.current
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("chat.heldLine"), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        AnimatedContent(FirstRunMotion.heldBadge(sending), transitionSpec = { fadeIn(if (reduce) OnboardingMotion.crossfade() else OnboardingMotion.snappy()) togetherWith fadeOut(OnboardingMotion.crossfade()) }, label = "heldBadge") { badge ->
            if (badge == FirstRunMotion.HeldBadge.CHECK) Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = TeemoonColors.verified, modifier = Modifier.size(14.dp))
            else HourglassGlyph(TeemoonColors.secondaryLabel, 12.dp)
        }
        Spacer(Modifier.size(4.dp))
        AnimatedContent(line, transitionSpec = { fadeIn(OnboardingMotion.crossfade()) togetherWith fadeOut(OnboardingMotion.crossfade()) }, label = "heldLine") { text ->
            Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"), color = TeemoonColors.secondaryLabel)
        }
    }
}

// ── F1 / F2: the fix-it card (MOTION 5) ──────────────────────────────────────────────────────────────────────────────

/**
 * The key fix where the send failed: title, body, the key field with its paste chip, the key page, "save and send"
 * (and F2's "send with something else"). It unfolds from its top edge (scale 0.92 + fade, a snappy spring), only a fade
 * under Reduce Motion. One success per save, one error and one small shake per rejection (KeyFixModel's counters).
 */
@Composable
fun KeyFixCard(
    model: KeyFixModel, store: KeyFixModel.Store, hapticsEnabled: Boolean,
    onSaved: () -> Unit, onSomethingElse: () -> Unit, onClose: () -> Unit, onOpenKeyPage: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** The tap on "save and send" itself: the save asks the provider first, so [onSaved] can come much later. */
    onSaveTapped: () -> Unit = {},
) {
    var version by remember { mutableIntStateOf(0) }
    remember(model) { model.onChange = { version++ }; model }
    @Suppress("UNUSED_VARIABLE") val tick = version
    val reduce = LocalReduceMotion.current
    val play = rememberOnboardingHaptic(hapticsEnabled)
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    // a preview or snapshot draws the resting state, not the first frame of the unfold
    val still = onboardingStill()
    var shown by remember { mutableStateOf(still) }
    LaunchedEffect(Unit) { shown = true }
    var saves by remember { mutableIntStateOf(model.saves) }
    var rejections by remember { mutableIntStateOf(model.rejections) }
    LaunchedEffect(model.saves) { play(OnboardingHaptics.onCount(saves, model.saves, OnboardingMotion.Haptic.SUCCESS)); saves = model.saves }
    LaunchedEffect(model.rejections) { play(OnboardingHaptics.onCount(rejections, model.rejections, OnboardingMotion.Haptic.ERROR)); rejections = model.rejections }
    fun save() { onSaveTapped(); scope.launch { if (model.save(store)) onSaved() else if (!store.stands(model.provider)) onClose() } }
    if (model.notStored) AlertFor(AlertSpec(KeyAddCopy.COULD_NOT_SAVE_KEY, "", listOf("ok" to { model.dismissNotStored() }), onDismiss = { model.dismissNotStored() }))
    // light's card is almost the pills' own fill: they take the white card there
    val pill = if (LocalLightStyle.current != null) TeemoonColors.groupedCard else TeemoonColors.fill
    AnimatedVisibility(shown, enter = if (reduce) fadeIn(OnboardingMotion.crossfade()) else fadeIn(OnboardingMotion.snappy()) + androidx.compose.animation.scaleIn(OnboardingMotion.snappy(), initialScale = 0.92f, transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)),
        modifier = modifier.testTag("chat.keyFix")) {
        Column(Modifier.fillMaxWidth().background(TeemoonColors.secondaryBackground, RoundedCornerShape(20.dp)).padding(vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(model.title, style = MaterialTheme.typography.titleSmall, color = TeemoonColors.label)
                    Text(model.body, style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.secondaryLabel)
                }
                Icon(Icons.Filled.Close, contentDescription = "close", tint = TeemoonColors.secondaryLabel, modifier = Modifier.size(20.dp).clickable(onClick = onClose))
            }
            Shake(model.rejections, reduce) {
                InsetField(model.key, { model.enter(it) }, placeholder = "api key", secret = true, sensitive = true, monospace = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (model.canSave) save() }),
                    trailing = { PasteChip(ground = pill) { scope.launch { readClipboardText(clipboard)?.let { t -> model.paste(t) } } } })
            }
            if (model.rejected) Text(model.rejectedLine, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.red, modifier = Modifier.padding(horizontal = 16.dp))
            model.refusal?.line?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.red, modifier = Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("key.notTaken")) }
            GroupFooter(model.trustLine)
            model.keyPage?.let { url -> Text(model.keyPageLabel, style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.tint,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).clickable { onOpenKeyPage(url) }) }
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
                PrimaryPill(KeyAddCopy.SAVE_AND_SEND_AGAIN, onClick = { save() }, enabled = model.canSave)
                if (model.checking) androidx.compose.material3.CircularProgressIndicator(Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).size(18.dp), strokeWidth = 2.dp, color = TeemoonColors.tintOnFill)
            }
            if (model.offersSomethingElse) FormButton(KeyAddCopy.SEND_WITH_SOMETHING_ELSE, onClick = onSomethingElse, ground = pill, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
    }
}

/** One small horizontal shake per bump of [trigger] (the shipped ShakeEffect's job); none under Reduce Motion. */
@Composable
fun Shake(trigger: Int, reduceMotion: Boolean, content: @Composable () -> Unit) {
    val offset = remember { androidx.compose.animation.core.Animatable(0f) }
    var last by remember { mutableIntStateOf(trigger) }
    LaunchedEffect(trigger) {
        if (trigger > last && !reduceMotion) for (x in listOf(8f, -6f, 4f, 0f)) offset.animateTo(x, OnboardingMotion.snappy())
        last = trigger
    }
    Box(Modifier.graphicsLayer { translationX = offset.value * density }) { content() }
}

/** The clipboard's text, read now — only ever inside a paste tap (B1: never on focus, which Android would announce). */
suspend fun readClipboardText(clipboard: androidx.compose.ui.platform.Clipboard): String? =
    clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

/** B1: the paste chip. The clipboard is read only inside this tap (never on focus). */
@Composable
fun PasteChip(ground: Color = TeemoonColors.fill, onPaste: () -> Unit) = FormButton(KeyAddCopy.PASTE, onClick = onPaste, modifier = Modifier.testTag("key.paste"), ground = ground)

/** B3: a rejected key's checklist with "check again", expanding under the field. */
@Composable
fun RejectedKeyChecklist(provider: String, onCheckAgain: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("key.rejectedChecklist"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(KeyAddCopy.rejectedTitle(provider), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.red)
        KeyAddCopy.REJECTED_CHECKLIST.forEachIndexed { i, line -> NumberedLine(i + 1, line) }
        Text(KeyAddCopy.CHECK_AGAIN, style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.tint, modifier = Modifier.clickable(onClick = onCheckAgain).padding(vertical = 4.dp))
    }
}

@Composable
private fun NumberedLine(n: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$n.", style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = TeemoonColors.secondaryLabel)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.label)
    }
}

// ── E2: the star ────────────────────────────────────────────────────────────────────────────────────────────────────

/** A star per model row: the equipped set. A pop on star, quiet on unstar; the model in use can't be unstarred. */
@Composable
fun StarButton(starred: Boolean, enabled: Boolean, onToggle: () -> Unit, hapticsEnabled: Boolean) {
    val play = rememberOnboardingHaptic(hapticsEnabled)
    val reduce = LocalReduceMotion.current
    val scale = remember { androidx.compose.animation.core.Animatable(1f) }
    var was by remember { mutableStateOf(starred) }
    LaunchedEffect(starred) {
        val h = OnboardingHaptics.star(was, starred)
        was = starred   // before the pop: a tap back during it cancels this, and the star stayed as large as it had grown
        play(h)
        if (h != null && !reduce) { scale.animateTo(1.25f, OnboardingMotion.snappy()); scale.animateTo(1f, OnboardingMotion.snappy()) }
        else if (scale.value != 1f) scale.animateTo(1f, OnboardingMotion.snappy())
    }
    Icon(Icons.Filled.Star, contentDescription = if (starred) KeyAddCopy.UNSTAR else KeyAddCopy.STAR,
        tint = if (starred) TeemoonColors.tint else TeemoonColors.tertiaryLabel,
        modifier = Modifier.size(22.dp).graphicsLayer { scaleX = scale.value; scaleY = scale.value }.clickable(enabled = enabled, onClick = onToggle).testTag("browser.star"))
}

// ── 1a / 4a: the empty chat's card ──────────────────────────────────────────────────────────────────────────────────

/** What the card's rows do; the root wires them to today's routes. */
class FirstRunActions(
    val onPhone: () -> Unit = {},
    val onComputer: () -> Unit = {},
    val onCloud: () -> Unit = {},
    /** The inline wi-fi question's answers. */
    val onDownloadAnyway: () -> Unit = {},
    val onWaitForWiFi: () -> Unit = {},
    val onElsewhere: () -> Unit = {},
    val onRestart: () -> Unit = {},
)

/**
 * 1a: "nothing is set up yet" with the three rows and their facts; the phone row's one tap, or its inline wi-fi
 * question ([ask]); 4a: the download card with figures and no time left. The moon settles, then the rows rise and fade
 * in, 50 ms apart (FirstRunMotion); under Reduce Motion they fade in together, unscaled.
 */
@Composable
fun FirstRunCardView(state: FirstRunCard.State, actions: FirstRunActions, ask: FirstRunCard.InlineAsk? = null, modifier: Modifier = Modifier) {
    val reduce = LocalReduceMotion.current
    val still = onboardingStill()
    var arrived by remember { mutableStateOf(still) }
    LaunchedEffect(Unit) { arrived = true }
    val moonScale = remember { androidx.compose.animation.core.Animatable(if (still) 1f else FirstRunMotion.moonStartScale(reduce)) }
    LaunchedEffect(Unit) { moonScale.animateTo(1f, OnboardingMotion.smooth()) }
    Column(modifier.widthIn(max = 420.dp).fillMaxWidth().padding(horizontal = 16.dp).semantics(mergeDescendants = false) {}.testTag("chat.firstRun"),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.graphicsLayer { scaleX = moonScale.value; scaleY = moonScale.value }) { MoonGlyph() }
        AnimatedContent(state, transitionSpec = { fadeIn(OnboardingMotion.smooth()) togetherWith fadeOut(OnboardingMotion.crossfade()) }, contentKey = { it::class }, label = "firstRun") { s ->
            when (s) {
                FirstRunCard.State.Hidden -> Unit
                is FirstRunCard.State.SetUp -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(FirstRunCopy.TITLE, style = MaterialTheme.typography.titleMedium, color = TeemoonColors.label)
                    Text(FirstRunCopy.BODY, style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.secondaryLabel, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    InsetGroup {
                        val rows = listOf(
                            Triple(ai.teemoon.providers.WhereLocality.PHONE, if (s.phone.alreadyHere) FirstRunCopy.use(s.phone.model.displayName.substringBefore(" ·").trim().lowercase()) else FirstRunCopy.PHONE, s.phone.facts to actions.onPhone),
                            Triple(ai.teemoon.providers.WhereLocality.HOME, FirstRunCopy.COMPUTER, FirstRunCopy.COMPUTER_FACTS to actions.onComputer),
                            Triple(ai.teemoon.providers.WhereLocality.CLOUD, FirstRunCopy.CLOUD, FirstRunCopy.CLOUD_FACTS to actions.onCloud),
                        )
                        rows.forEachIndexed { i, (glyph, title, factsAndTap) ->
                            val delayMs = (FirstRunMotion.rowDelay(i, reduce) * 1000).toInt()
                            AnimatedVisibility(arrived, enter = fadeIn(OnboardingSpecs.entrance(delayMs)) +
                                    (if (reduce) androidx.compose.animation.EnterTransition.None else androidx.compose.animation.slideInVertically(OnboardingSpecs.rise(delayMs)) { FirstRunMotion.ROW_RISE_DP * 3 })) {
                                Column {
                                    InsetRow(title, onClick = factsAndTap.second, chevron = true, titleMaxLines = 2,
                                        leading = { LocalityGlyph(glyph, tint = rowIconTint()) },
                                        modifier = Modifier.testTag("firstRun.row.$i"))
                                    // the deciding facts, each on its own line, never cut
                                    Column(Modifier.padding(start = 52.dp, end = 16.dp, bottom = 10.dp).offset(y = (-6).dp)) {
                                        factsAndTap.first.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel) }
                                    }
                                    if (i == 0) {
                                        s.phone.caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (s.phone.captionWarns) TeemoonColors.warning else TeemoonColors.secondaryLabel, modifier = Modifier.padding(start = 52.dp, end = 16.dp, bottom = 8.dp)) }
                                        // the last question stays drawn while its room closes
                                        var asked by remember { mutableStateOf(ask) }
                                        if (ask != null) asked = ask
                                        AnimatedVisibility(ask != null, enter = fadeIn(OnboardingMotion.snappy()) + (if (reduce) androidx.compose.animation.EnterTransition.None else expandVertically(OnboardingMotion.snappy())),
                                            exit = fadeOut(OnboardingMotion.crossfade()) + (if (reduce) androidx.compose.animation.ExitTransition.None else shrinkVertically(OnboardingMotion.snappy()))) {
                                            asked?.let { InlineWiFiAsk(it, actions) }
                                        }
                                    }
                                    if (i < 2) InsetDivider(52.dp)
                                }
                            }
                        }
                    }
                }
                is FirstRunCard.State.Downloading -> DownloadCard(s.download, actions)
            }
        }
    }
}

@Composable
private fun InlineWiFiAsk(ask: FirstRunCard.InlineAsk, actions: FirstRunActions) {
    Column(Modifier.fillMaxWidth().padding(start = 52.dp, end = 16.dp, bottom = 12.dp).testTag("firstRun.wifiAsk"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(ask.message, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Capsule(ask.downloadLabel, onClick = actions.onDownloadAnyway, raised = true)
            Capsule(ask.waitLabel, onClick = actions.onWaitForWiFi, raised = true)
        }
    }
}

@Composable
private fun DownloadCard(d: FirstRunCard.Download, actions: FirstRunActions) {
    val reduce = LocalReduceMotion.current
    Column(Modifier.fillMaxWidth().background(TeemoonColors.secondaryBackground, RoundedCornerShape(20.dp)).padding(16.dp).testTag("firstRun.download"),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(FirstRunCopy.downloadingTitle(d.name), style = MaterialTheme.typography.titleSmall, color = TeemoonColors.label)
        if (d.stopped) {
            Text(FirstRunCopy.STOPPED, style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.secondaryLabel)
            PrimaryPill(FirstRunCopy.RESTART, onClick = actions.onRestart)
        } else {
            // the bar fills on a smooth spring; under Reduce Motion it jumps
            val fraction by androidx.compose.animation.core.animateFloatAsState((d.fraction ?: 0.0).toFloat(), if (reduce) androidx.compose.animation.core.snap() else OnboardingMotion.smooth(), label = "download")
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(4.dp), color = TeemoonColors.tintFill, trackColor = TeemoonColors.separator)
            AnimatedContent(d.figures, transitionSpec = { fadeIn(OnboardingMotion.crossfade()) togetherWith fadeOut(OnboardingMotion.crossfade()) }, label = "figures") {
                Text(it, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"), color = TeemoonColors.secondaryLabel, modifier = Modifier.testTag("firstRun.figures"))
            }
            Text(FirstRunCopy.queueLine(d.name), style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.label)
        }
        Text(FirstRunCopy.ELSEWHERE, style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.tint, modifier = Modifier.clickable(onClick = actions.onElsewhere).padding(vertical = 4.dp))
    }
}
