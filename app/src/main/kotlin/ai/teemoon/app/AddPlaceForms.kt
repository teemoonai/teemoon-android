// android-first: iOS port pending (1.2.2)
//
// The three add forms (1.2.2, the maintainer's call, 2026-12-22): a known provider's key, a computer, a custom server. Each asks
// for one thing first; the rest is under "advanced", which never hides the host a key goes to or the http warning. Layout only:
// which form, what each line says and what can be tapped are AddEditProviderModel's (AddFormsTest), every new word is
// FirstRunScreensCopy's, every duration OnboardingMotion's. Editing a saved setup is AddEditProviderScreen's full form.
package ai.teemoon.app

import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.AddEditProviderModel.ConnState
import ai.teemoon.providers.ComputerEngine
import ai.teemoon.providers.ComputerSetupCopy
import ai.teemoon.providers.EndpointScheme
import ai.teemoon.providers.FirstRunScreensCopy
import ai.teemoon.providers.KeyAddCopy
import ai.teemoon.providers.KeyMask
import ai.teemoon.providers.ModelCatalog
import ai.teemoon.providers.NothingAnswered
import ai.teemoon.providers.OllamaDownloadCenter
import ai.teemoon.providers.Provider
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonSkippableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.net.URI
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** At this text size and up a row's button goes under its text: beside it, neither had room on a narrow phone. */
private const val STACKS_AT = 1.5f

// ── the shared pieces ───────────────────────────────────────────────────────────────────────────────────────────────

/** A field inside an [InsetGroup] with what it is said under it ("label", "address", "if it needs one"), and its button. */
@Composable
internal fun FormField(
    value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, caption: String? = null,
    /** False: a long value wraps and is never cut (an address). */
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions(autoCorrectEnabled = false), keyboardActions: KeyboardActions = KeyboardActions.Default,
    transformation: (focused: Boolean) -> VisualTransformation = { VisualTransformation.None },
    placeholderColor: Color = TeemoonColors.secondaryLabel, focusRequester: FocusRequester? = null, onFocus: (Boolean) -> Unit = {},
    fieldTag: String? = null, trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val style = MaterialTheme.typography.bodyLarge.copy(color = TeemoonColors.label)
    val stacks = trailing != null && LocalDensity.current.fontScale >= STACKS_AT
    val field: @Composable (Modifier) -> Unit = { m ->
        Column(m, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicTextField(value, { new -> onValueChange(if (singleLine) new else new.replace("\n", "")) },
                modifier = Modifier.fillMaxWidth().let { b -> focusRequester?.let { b.focusRequester(it) } ?: b }.let { b -> fieldTag?.let { b.testTag(it) } ?: b }.onFocusChanged { focused = it.isFocused; onFocus(it.isFocused) },
                textStyle = style, singleLine = singleLine, cursorBrush = SolidColor(TeemoonColors.tint), keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
                visualTransformation = transformation(focused),
                decorationBox = { inner -> Box { if (value.isEmpty()) Text(placeholder, style = style, color = placeholderColor); inner() } })
            caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel) }
        }
    }
    ButtonRow(stacks, modifier, trailing) { field(it) }
}

/** What a row says, and its buttons beside it — or, [stacks], under it. */
@Composable
private fun ButtonRow(stacks: Boolean, modifier: Modifier = Modifier, trailing: (@Composable RowScope.() -> Unit)?, content: @Composable (Modifier) -> Unit) {
    val pad = modifier.fillMaxWidth().keepsRowAboveKeyboard().defaultMinSize(minHeight = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp)
    if (stacks) Column(pad, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        content(Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { trailing?.invoke(this) }
    }
    else Row(pad, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        content(Modifier.weight(1f)); trailing?.invoke(this)
    }
}

/** A row's small button ("paste", "connect"): the kit's resting capsule, growing with its label. */
@Composable
internal fun FormButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, ground: Color = TeemoonColors.fill) {
    Box(modifier.clip(CircleShape).background(ground).clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 32.dp).padding(horizontal = 14.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = if (enabled) TeemoonColors.label else TeemoonColors.secondaryLabel, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** What to do about a key that couldn't be checked: two neutral pills, under the message's own text (a card has one accent text at most). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UncheckedActions(canSave: Boolean, onTryAgain: () -> Unit, onSaveUnchecked: () -> Unit) =
    FlowRow(Modifier.fillMaxWidth().padding(start = 52.dp, end = 16.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FormButton(FirstRunScreensCopy.TRY_AGAIN, onClick = onTryAgain, modifier = Modifier.testTag("key.tryAgain"))
        if (canSave) FormButton(FirstRunScreensCopy.SAVE_WITHOUT_CHECKING, onClick = onSaveUnchecked, modifier = Modifier.testTag("key.saveUnchecked"))
    }

/** The key at rest: [KeyMask]'s first few and last four characters. Typing shows dots, as any key field. */
private object MaskedKey : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val shown = KeyMask.masked(text.text); val n = text.length
        return TransformedText(AnnotatedString(shown), object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = if (offset >= n) shown.length else minOf(offset, shown.length)
            override fun transformedToOriginal(offset: Int) = if (offset >= shown.length) n else minOf(offset, n)
        })
    }
}

/**
 * The key, with paste always beside it and the eye once there is one. A refused or missing key shakes the row once; only a
 * missing one takes the focus (a refused one stays readable at rest, and its message is not under the keyboard).
 */
@Composable
@NonSkippableComposable
private fun KeyRow(model: AddEditProviderModel, mutate: (() -> Unit) -> Unit, placeholder: String, caption: String? = null, onDone: () -> Unit) {
    val scope = rememberCoroutineScope(); val clipboard = LocalClipboard.current; val context = LocalContext.current
    var keyCopied by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val shake = remember { Animatable(0f) }
    val motion = Motion
    LaunchedEffect(model.keyFocusRequest) {
        if (model.keyFocusRequest == 0) return@LaunchedEffect
        if (model.apiKey.isBlank()) runCatching { focus.requestFocus() }
        shake.snapTo(0f); shake.animateTo(1f, motion.shake())
    }
    LaunchedEffect(model.keyShakes) { if (model.keyShakes > 0) { shake.snapTo(0f); shake.animateTo(1f, motion.shake()) } }
    val whole = guardRevealedKey(model.showAPIKey && model.apiKey.isNotEmpty(), onMask = { mutate { model.showAPIKey = false } })
    val missing = model.keyFieldError != null && model.apiKey.isBlank()
    FormField(model.apiKey, { mutate { model.enterKey(it) } }, placeholder, caption = caption,
        modifier = Modifier.graphicsLayer { translationX = 8.dp.toPx() * sin(shake.value * Math.PI.toFloat() * 3f) }.testTag("key.row"),
        singleLine = !whole, fieldTag = "key.field", focusRequester = focus, placeholderColor = if (missing) TeemoonColors.red else TeemoonColors.secondaryLabel,
        // a credential, shown or not: the keyboard keeps nothing of it (InsetField.sensitive)
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onDone() }),
        transformation = { focused -> if (whole) VisualTransformation.None else if (focused) PasswordVisualTransformation() else MaskedKey }) {
        // a saved setup's key can be copied, as its full form let it be: square.on.square, a checkmark for 1.5 s once copied
        if (model.isEditing && model.apiKey.isNotEmpty()) Box(Modifier.clickable { Clipboard.copySensitive(context, model.apiKey); keyCopied = true; scope.launch { delay(1_500); keyCopied = false } }.testTag("key.copy").semantics { contentDescription = A11yLabels.COPY_KEY }) {
            if (keyCopied) SelectedCheck() else CopyGlyph(rowIconTint())
        }
        val eye = if (model.showAPIKey) A11yLabels.HIDE_KEY else A11yLabels.SHOW_KEY   // read here: a semantics block that reads the model alone is never run again
        if (model.apiKey.isNotEmpty()) Box(Modifier.clickable { mutate { model.showAPIKey = !model.showAPIKey } }.semantics { contentDescription = eye }) { EyeGlyph(open = !model.showAPIKey, tint = rowIconTint()) }
        // the clipboard is read only inside this tap
        FormButton(KeyAddCopy.PASTE, onClick = { scope.launch { readClipboardText(clipboard).let { t -> mutate { model.paste(t) } } } }, modifier = Modifier.testTag("key.paste"))
    }
    if (missing) Text(model.keyFieldError!!.lowercase(), style = MaterialTheme.typography.bodySmall, color = TeemoonColors.red, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp).testTag("provider.keyFieldError"))
    model.keyRefusal?.line?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.red, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("key.notTaken")) }
}

/** A message in the card, where it is about something: a mark, a title, and what to do. [body] rises line by line when it is tips. */
@Composable
internal fun FormMessage(title: String, body: List<String>, color: Color, titleColor: Color = color, modifier: Modifier = Modifier, bodyKey: Any? = title) {
    val reduce = LocalReduceMotion.current; val still = onboardingStill()
    var shown by remember(bodyKey) { mutableStateOf(still) }
    LaunchedEffect(bodyKey) { shown = true }
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(24.dp).padding(top = 3.dp), contentAlignment = Alignment.TopCenter) { FilledCircleGlyph("!", color, size = 18.dp) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = titleColor)
            body.forEachIndexed { i, line ->
                val delayMs = if (reduce) 0 else (i * FirstRunMotion.ROW_STAGGER * 1000).toInt()
                AnimatedVisibility(shown, enter = fadeIn(OnboardingSpecs.entrance(delayMs)) + if (reduce) EnterTransition.None else expandVertically(OnboardingMotion.snappy()) + slideInVertically(OnboardingSpecs.rise(delayMs)) { it / 2 }) {
                    Text(line, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
                }
            }
        }
    }
}

/** Something that comes and goes inside a card: it expands from its top edge as it fades in (Reduce Motion: only the fade). */
@Composable
internal fun Reveal(visible: Boolean, content: @Composable () -> Unit) {
    val reduce = LocalReduceMotion.current
    if (onboardingStill()) { if (visible) content(); return }
    AnimatedVisibility(visible, enter = fadeIn(if (reduce) OnboardingMotion.crossfade() else OnboardingMotion.snappy()) + if (reduce) EnterTransition.None else expandVertically(OnboardingMotion.snappy()),
        exit = fadeOut(OnboardingMotion.crossfade()) + if (reduce) ExitTransition.None else shrinkVertically(OnboardingMotion.snappy())) { content() }
}

/** "advanced", closed until it is tapped, saying what it holds. */
@Composable
private fun Advanced(open: Boolean, onToggle: () -> Unit, holds: String, content: @Composable ColumnScope.() -> Unit) {
    InsetGroup(Modifier.padding(top = 16.dp)) {
        InsetRow(FirstRunScreensCopy.ADVANCED, subtitle = if (open) null else holds, onClick = onToggle, modifier = Modifier.testTag("form.advanced").semantics { stateDescription = if (open) "expanded" else "collapsed" },
            trailing = { Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null, tint = TeemoonColors.tertiaryLabel, modifier = Modifier.size(20.dp)) })
        Reveal(open) { Column { content() } }
    }
}

/**
 * The green check: a filled disc whose mark is drawn in once, when it appears (Reduce Motion: whole at once). A key that works,
 * a computer that answered, a saved setup, a model that finished downloading.
 */
@Composable
internal fun GreenCheck(description: String?, sizeDp: Dp = 22.dp, modifier: Modifier = Modifier) {
    val whole = LocalReduceMotion.current || onboardingStill()
    val drawn = remember { Animatable(if (whole) 1f else 0f) }
    LaunchedEffect(Unit) { drawn.animateTo(1f, OnboardingMotion.smooth()) }
    val ink = TeemoonColors.groupedBackground; val fill = TeemoonColors.verified
    Canvas(modifier.size(sizeDp).let { m -> description?.let { d -> m.semantics { contentDescription = d } } ?: m }) {
        val w = size.width
        drawCircle(fill)
        val mark = Path().apply { moveTo(w * 0.29f, w * 0.52f); lineTo(w * 0.44f, w * 0.67f); lineTo(w * 0.72f, w * 0.36f) }
        val measure = PathMeasure().apply { setPath(mark, false) }
        val part = Path().also { measure.getSegment(0f, measure.length * drawn.value.coerceIn(0f, 1f), it, true) }
        drawPath(part, ink, style = Stroke(w * 0.1f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** A short text whose changed characters roll (iOS `.numericText()`): a port, a percent, a count. One text to TalkBack. */
@Composable
internal fun RollingText(value: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val tabular = style.copy(fontFeatureSettings = "tnum")
    if (onboardingStill()) { Text(value, style = tabular, color = color, maxLines = 1, softWrap = false, modifier = modifier); return }
    val reduce = LocalReduceMotion.current
    Row(modifier.clearAndSetSemantics { text = AnnotatedString(value) }) {
        value.forEachIndexed { i, c ->
            // keyed from the end, so "9%" → "10%" rolls its digits and keeps its sign
            androidx.compose.runtime.key(value.length - i) {
                AnimatedContent(c, label = "roll", transitionSpec = {
                    (if (reduce) fadeIn(OnboardingMotion.crossfade()) togetherWith fadeOut(OnboardingMotion.crossfade())
                    else (slideInVertically(OnboardingMotion.snappy()) { it } + fadeIn(OnboardingMotion.snappy())) togetherWith (slideOutVertically(OnboardingMotion.snappy()) { -it } + fadeOut(OnboardingMotion.snappy())))
                        .using(SizeTransform(clip = true))
                }) { Text(it.toString(), style = tabular, color = color, maxLines = 1, softWrap = false) }
            }
        }
    }
}

/** The save button is its own progress: "save", a spinner, a green check, always the same pill in the same place. */
@Composable
@NonSkippableComposable
internal fun SaveControl(model: AddEditProviderModel, onSave: () -> Unit) {
    val state = model.saveButton
    if (state == AddEditProviderModel.SaveButton.SAVE) PillButton("save", modifier = Modifier.testTag("provider.save").then(model.saveHint?.let { why -> Modifier.semantics { stateDescription = why } } ?: Modifier), onClick = onSave,
        tint = if (model.canTapSave) chromeTint() else TeemoonColors.secondaryLabel, enabled = model.canTapSave)
    else Box(Modifier.size(width = 60.dp, height = 44.dp).floatingSurface(CircleShape, chromeBackground()).testTag(if (state == AddEditProviderModel.SaveButton.CHECKING) "provider.save.checking" else "provider.save.saved")
        .semantics { contentDescription = if (state == AddEditProviderModel.SaveButton.CHECKING) "checking the key" else "saved" }, contentAlignment = Alignment.Center) {
        if (state == AddEditProviderModel.SaveButton.CHECKING) {
            // a snapshot's one frame of the spinner is a sliver: it draws a part-turn instead
            if (onboardingStill()) androidx.compose.material3.CircularProgressIndicator(progress = { 0.3f }, Modifier.size(20.dp), strokeWidth = 2.dp, color = TeemoonColors.secondaryLabel, trackColor = TeemoonColors.fill)
            else androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = TeemoonColors.secondaryLabel)
        }
        else GreenCheck(null, 24.dp)
    }
}

@Composable
private fun BadAddress(model: AddEditProviderModel) {
    if (model.endpointHost.isNotBlank() && model.fullEndpointURL == null)
        Text("that doesn't look like a valid url", style = MaterialTheme.typography.bodySmall, color = TeemoonColors.red, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
}

private val addressKeyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Go)

// ── a known provider's key ──────────────────────────────────────────────────────────────────────────────────────────

@Composable
@NonSkippableComposable
internal fun ProviderKeyForm(model: AddEditProviderModel, mutate: (() -> Unit) -> Unit, onSave: () -> Unit, onSaveUnchecked: () -> Unit, onBrowse: () -> Unit, advancedOpen: Boolean = false) {
    val uri = LocalUriHandler.current
    val provider = model.providerWord
    var advanced by remember { mutableStateOf(advancedOpen) }
    InsetGroup {
        KeyRow(model, mutate, FirstRunScreensCopy.KEY_PLACEHOLDER, onDone = { if (model.canTapSave) onSave() })
        // one message under the key, and nothing said twice
        Reveal(model.showsRejectedChecklist) { FormMessage(KeyAddCopy.rejectedTitle(provider), listOf(model.rejectedTips), TeemoonColors.red, modifier = Modifier.testTag("key.rejected")) }
        Reveal(model.couldNotCheckKey) { Column { FormMessage(FirstRunScreensCopy.couldNotCheck(provider), listOf(FirstRunScreensCopy.COULD_NOT_CHECK_BODY), TeemoonColors.warningMark, titleColor = TeemoonColors.label, modifier = Modifier.testTag("key.couldNotCheck"))
            UncheckedActions(model.canSaveUnchecked, onTryAgain = onSave, onSaveUnchecked = onSaveUnchecked) } }
        if (!model.couldNotCheckKey) model.providerConsoleURL?.let { url ->
            InsetRow(FirstRunScreensCopy.getKey(provider), onClick = { uri.openUri(url) }, titleColor = TeemoonColors.tint, titleMaxLines = 2, leading = { ArrowUpRightGlyph(rowIconTint()) }, modifier = Modifier.testTag("key.get"))
        }
    }
    GroupFooter(listOfNotNull(FirstRunScreensCopy.HTTP_WARNING.takeIf { model.scheme == EndpointScheme.HTTP }, model.keyFooter, model.notCheckedLine).joinToString("\n"), modifier = Modifier.testTag("key.footer"))
    if (model.showsStartingModel) model.startingModelName?.let { name -> InsetGroup(Modifier.padding(top = 16.dp)) {
        // no list to show before a key where the provider's list needs one
        val opens = !model.probeBlockedOnMissingKey
        InsetRow(name, subtitle = FirstRunScreensCopy.STARTING_MODEL, titleMaxLines = 3, subtitleMaxLines = Int.MAX_VALUE, onClick = onBrowse.takeIf { opens }, chevron = opens, modifier = Modifier.testTag("form.startingModel"))
    } }
    Advanced(advanced, { advanced = !advanced }, FirstRunScreensCopy.IN_ADVANCED_KEY) {
        InsetDivider()
        FormField(model.name, { mutate { model.name = it } }, provider, caption = FirstRunScreensCopy.LABEL, fieldTag = "form.label")
        InsetDivider()
        Column(Modifier.padding(top = 12.dp)) {
            Box(Modifier.padding(horizontal = 16.dp)) { SchemeChip(model, mutate) }
            FormField(model.endpointHost, { mutate { model.endpointEdited(it) } }, model.endpointPlaceholder, caption = FirstRunScreensCopy.ADDRESS, singleLine = false, keyboardOptions = addressKeyboard, fieldTag = "form.address")
        }
        BadAddress(model)
    }
    Reveal(advanced) { GroupFooter(FirstRunScreensCopy.changeAddress(provider)) }
}

// ── a computer, a custom server ─────────────────────────────────────────────────────────────────────────────────────

/** Where a server's own pull is, for the two forms that can start one before anything is saved. */
internal class FormDownloads(val here: List<OllamaDownloadCenter.Download>, val onCancel: (String) -> Unit, val onDownload: (() -> Unit)?)

@OptIn(ExperimentalLayoutApi::class)
@Composable
@NonSkippableComposable
internal fun ComputerForm(model: AddEditProviderModel, mutate: (() -> Unit) -> Unit, onConnect: () -> Unit, onSave: () -> Unit, onSaveUnchecked: () -> Unit, downloads: FormDownloads, addressFocus: FocusRequester, hapticsEnabled: Boolean, advancedOpen: Boolean = false) {
    // a server that asks for a key opens the field it is typed in
    var advanced by remember(model.serverNeedsKey) { mutableStateOf(advancedOpen || model.serverNeedsKey) }
    var focused by remember { mutableStateOf(false) }
    val connected = model.conn == ConnState.Connected; val asking = model.conn == ConnState.Testing
    val style = MaterialTheme.typography.bodyLarge
    InsetGroup {
        EngineRow(model.engine, { mutate { model.pickEngine(it) } }, hapticsEnabled)
        ButtonRow(LocalDensity.current.fontScale >= STACKS_AT, Modifier.clickable(interactionSource = null, indication = null) { runCatching { addressFocus.requestFocus() } }, trailing = { ConnectControl(model, onConnect) }) { m ->
            // the address, and the port teemoon adds right after it, in the quieter ink: together they are what is asked
            FlowRow(m, itemVerticalAlignment = Alignment.CenterVertically) {
                val empty = model.endpointHost.isEmpty()
                BasicTextField(model.endpointHost, { mutate { model.endpointEdited(it) } }, singleLine = true, textStyle = style.copy(color = TeemoonColors.label), cursorBrush = SolidColor(TeemoonColors.tint),
                    keyboardOptions = addressKeyboard, keyboardActions = KeyboardActions(onGo = { if (model.canConnect) onConnect() }),
                    modifier = (if (empty) Modifier.fillMaxWidth() else Modifier.width(IntrinsicSize.Min)).focusRequester(addressFocus).onFocusChanged { focused = it.isFocused }.testTag("computer.address"),
                    decorationBox = { inner -> Box { if (empty) Text(model.endpointPlaceholder, style = style, color = TeemoonColors.secondaryLabel); inner() } })
                model.filledPort?.let { RollingText(":$it", style, TeemoonColors.secondaryLabel, Modifier.testTag("computer.port")) }
            }
        }
        BadAddress(model)
        if (focused && !connected && !asking) Suggestions(model, mutate)
        // a key that couldn't be checked: its words offer "try again, or save it unchecked", so the buttons are here too
        ConnectMessages(model) { UncheckedActions(model.canSaveUnchecked, onTryAgain = onSave, onSaveUnchecked = onSaveUnchecked) }
    }
    GroupFooter(model.addressFooter, modifier = Modifier.testTag("form.footer"))
    ServerModels(model, mutate, downloads, onConnect)
    Advanced(advanced, { advanced = !advanced }, FirstRunScreensCopy.IN_ADVANCED_COMPUTER) {
        InsetDivider()
        FormField(model.name, { mutate { model.name = it } }, model.computerLabelExample, caption = FirstRunScreensCopy.LABEL, fieldTag = "form.label")
        InsetDivider()
        ToggleInsetRow(FirstRunScreensCopy.USE_HTTPS, model.scheme == EndpointScheme.HTTPS, { on -> mutate { model.switchScheme(if (on) EndpointScheme.HTTPS else EndpointScheme.HTTP) } })
        InsetDivider()
        KeyRow(model, mutate, FirstRunScreensCopy.API_KEY, caption = FirstRunScreensCopy.OPTIONAL.takeIf { !model.serverNeedsKey }, onDone = { if (model.canConnect) onConnect() })
    }
}

@Composable
@NonSkippableComposable
internal fun CustomServerForm(model: AddEditProviderModel, mutate: (() -> Unit) -> Unit, onConnect: () -> Unit, onSave: () -> Unit, onSaveUnchecked: () -> Unit, downloads: FormDownloads, addressFocus: FocusRequester, hapticsEnabled: Boolean, advancedOpen: Boolean = false) {
    var advanced by remember { mutableStateOf(advancedOpen) }
    var focused by remember { mutableStateOf(false) }
    val connected = model.conn == ConnState.Connected
    InsetGroup {
        FormField(model.endpointHost, { mutate { model.endpointEdited(it) } }, model.endpointPlaceholder, caption = FirstRunScreensCopy.ADDRESS, singleLine = false, keyboardOptions = addressKeyboard,
            keyboardActions = KeyboardActions(onGo = { if (model.canConnect) onConnect() }), focusRequester = addressFocus, onFocus = { focused = it }, fieldTag = "form.address")
        BadAddress(model)
        if (focused && !connected) Suggestions(model, mutate)
        KeyRow(model, mutate, FirstRunScreensCopy.KEY_PLACEHOLDER, caption = FirstRunScreensCopy.IF_IT_NEEDS_ONE.takeIf { model.keyMayBeLeftOut }, onDone = { if (model.canConnect) onConnect() })
        ConnectMessages(model) { UncheckedActions(model.canSaveUnchecked, onTryAgain = onSave, onSaveUnchecked = onSaveUnchecked) }
        val asking = model.conn == ConnState.Testing && !model.checkingKeyForSave
        InsetRow(if (asking) FirstRunScreensCopy.CONNECTING else FirstRunScreensCopy.CONNECT, onClick = onConnect.takeIf { model.canConnect && !connected }, titleColor = if (model.canConnect && !connected) TeemoonColors.tint else TeemoonColors.secondaryLabel,
            modifier = Modifier.testTag("form.connect").pulse(asking), trailing = { if (connected) GreenCheck("connected") })
    }
    GroupFooter(model.addressFooter, modifier = Modifier.testTag("form.footer"))
    ServerModels(model, mutate, downloads, onConnect)
    Advanced(advanced, { advanced = !advanced }, FirstRunScreensCopy.IN_ADVANCED_CUSTOM) {
        InsetDivider()
        FormField(model.name, { mutate { model.name = it } }, FirstRunScreensCopy.LABEL, caption = FirstRunScreensCopy.LABEL.takeIf { model.name.isNotEmpty() }, fieldTag = "form.label")
        InsetDivider()
        ToggleInsetRow(FirstRunScreensCopy.USE_HTTP, model.scheme == EndpointScheme.HTTP, { on -> mutate { model.switchScheme(if (on) EndpointScheme.HTTP else EndpointScheme.HTTPS) } })
        if (model.offersApiChoice) { InsetDivider(); ApiRow(model, mutate, hapticsEnabled) }
    }
}

/** What the last ask or save said, in the card: nothing answered, a key to add or fix, a key that couldn't be checked, or one line. */
@Composable
@NonSkippableComposable
private fun ConnectMessages(model: AddEditProviderModel, uncheckedActions: @Composable () -> Unit = {}) {
    val help = model.nothingAnswered
    // the words stay while the message leaves
    var lastHelp by remember { mutableStateOf<NothingAnswered?>(null) }
    if (help != null) lastHelp = help
    Reveal(help != null) { (help ?: lastHelp)?.let { FormMessage(it.title, it.steps, TeemoonColors.red, modifier = Modifier.testTag("computer.nothingAnswered")) } }
    Reveal(model.serverNeedsKey) { FormMessage(FirstRunScreensCopy.SERVER_NEEDS_A_KEY, emptyList(), TeemoonColors.warningMark, titleColor = TeemoonColors.label) }
    Reveal(model.keyRefused) { FormMessage(KeyAddCopy.rejectedTitle(model.providerWord), listOf(model.rejectedTips), TeemoonColors.red, modifier = Modifier.testTag("key.rejected")) }
    Reveal(model.couldNotCheckKey) { Column { FormMessage(FirstRunScreensCopy.couldNotCheck(model.providerWord), listOf(FirstRunScreensCopy.COULD_NOT_CHECK_BODY), TeemoonColors.warningMark, titleColor = TeemoonColors.label, modifier = Modifier.testTag("key.couldNotCheck")); uncheckedActions() } }
    val failure = model.connectFailure
    Reveal(failure != null) { FormMessage(failure.orEmpty(), emptyList(), TeemoonColors.red, titleColor = TeemoonColors.label) }
}

/** The one "connect" button: it pulses while the computer is asked, and a green check takes its place once it answered. */
@Composable
@NonSkippableComposable
private fun ConnectControl(model: AddEditProviderModel, onConnect: () -> Unit) {
    val asking = model.conn == ConnState.Testing && !model.checkingKeyForSave
    val reduce = LocalReduceMotion.current
    val drawn: @Composable (Boolean) -> Unit = { connected ->
        if (connected) GreenCheck("connected", 24.dp)
        else FormButton(if (asking) FirstRunScreensCopy.CONNECTING else FirstRunScreensCopy.CONNECT, onConnect, enabled = model.canConnect, modifier = Modifier.testTag("form.connect").pulse(asking))
    }
    if (onboardingStill()) drawn(model.conn == ConnState.Connected)
    else AnimatedContent(model.conn == ConnState.Connected, label = "connect", contentAlignment = Alignment.CenterEnd,
        transitionSpec = { fadeIn(if (reduce) OnboardingMotion.crossfade() else OnboardingMotion.snappy()) togetherWith fadeOut(OnboardingMotion.crossfade()) }) { drawn(it) }
}

/** Breathing while something is being asked; still under Reduce Motion (its words say it). */
@Composable
private fun Modifier.pulse(on: Boolean): Modifier {
    if (!on || LocalReduceMotion.current || onboardingStill()) return this
    val a by rememberInfiniteTransition(label = "pulse").animateFloat(1f, OnboardingMotion.PULSE_LOW, Motion.breath(), label = "pulseAlpha")
    return graphicsLayer { alpha = a }
}

/** "what's running on it?": a menu, because the pick is one word and the port says what it did. */
@Composable
private fun EngineRow(selected: ComputerEngine, onPick: (ComputerEngine) -> Unit, hapticsEnabled: Boolean) =
    MenuRow(ComputerSetupCopy.ENGINE_QUESTION, selected.label, ComputerEngine.entries, selected, { it.label }, onPick, "computer.engine", hapticsEnabled)

/**
 * Which API the server speaks: "automatic" until one is chosen, with what was found beside it. A menu of three, as the engine's.
 */
@Composable
@NonSkippableComposable
private fun ApiRow(model: AddEditProviderModel, mutate: (() -> Unit) -> Unit, hapticsEnabled: Boolean) {
    fun word(api: Provider.WireFormat?) = when (api) {
        null -> FirstRunScreensCopy.API_AUTOMATIC
        Provider.WireFormat.OPENAI_CHAT -> FirstRunScreensCopy.API_CHAT_COMPLETIONS
        Provider.WireFormat.ANTHROPIC_MESSAGES -> FirstRunScreensCopy.API_MESSAGES
    }
    val found = model.resolvedApi?.takeIf { model.apiChoice == null }
    MenuRow(FirstRunScreensCopy.API, listOfNotNull(word(model.apiChoice), found?.let(::word)).joinToString(" · "),
        listOf(null, Provider.WireFormat.OPENAI_CHAT, Provider.WireFormat.ANTHROPIC_MESSAGES), model.apiChoice, ::word, { mutate { model.chooseApi(it) } }, "form.api", hapticsEnabled)
}

/** A row whose value is picked from a short menu: what is asked, the value, a chevron. */
@Composable
private fun <T> MenuRow(title: String, value: String, options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit, tag: String, hapticsEnabled: Boolean) {
    val play = rememberOnboardingHaptic(hapticsEnabled)
    var open by remember { mutableStateOf(false) }
    val stacks = LocalDensity.current.fontScale >= STACKS_AT
    val shown: @Composable () -> Unit = {
        Box {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                // under its title at the largest text it wraps: the value is never cut, and the chevron never pushed off
                Text(value, style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.secondaryLabel, maxLines = if (stacks) Int.MAX_VALUE else 1, softWrap = stacks, modifier = Modifier.weight(1f, fill = false))
                Icon(Icons.Filled.KeyboardArrowDown, null, tint = TeemoonColors.secondaryLabel, modifier = Modifier.size(18.dp))
            }
            DropdownMenu(open, onDismissRequest = { open = false }) {
                options.forEach { e ->
                    DropdownMenuItem(text = { Text(label(e)) }, trailingIcon = if (e == selected) ({ SelectedCheck() }) else null, modifier = Modifier.testTag("$tag.${label(e)}"),
                        onClick = { open = false; if (e != selected) { play(OnboardingMotion.Haptic.SELECTION); onPick(e) } })
                }
            }
        }
    }
    ButtonRow(stacks, Modifier.clickable(role = Role.DropdownList) { open = true }.testTag(tag).semantics(mergeDescendants = true) {}, trailing = { shown() }) { m ->
        Text(title, style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.label, modifier = m)
    }
}

/** Addresses saved before that hold what is typed, while the field is being edited. */
@Composable
@NonSkippableComposable
private fun Suggestions(model: AddEditProviderModel, mutate: (() -> Unit) -> Unit) = model.endpointSuggestions.forEach { s ->
    InsetRow(s.hostPath.lowercase(), onClick = { mutate { model.applySuggestion(s) } }, leading = { RefreshGlyph(TeemoonColors.secondaryLabel, sizeDp = 14.dp) })
}

/** The models a connected server answered with, to pick from; none yet, and what can be done about it; or a field for one by hand. */
@Composable
@NonSkippableComposable
private fun ServerModels(model: AddEditProviderModel, mutate: (() -> Unit) -> Unit, downloads: FormDownloads, onLookAgain: () -> Unit) {
    if (model.conn == ConnState.Connected && model.fetchedModels.isEmpty()) {
        InsetGroup(Modifier.padding(top = 16.dp)) {
            downloads.here.forEach { d -> DownloadingModelRow(d) { downloads.onCancel(d.id) } }
            if (downloads.here.isEmpty() && model.offersServerDownload && downloads.onDownload != null) InsetRow(model.serverDownloadLabel, onClick = downloads.onDownload, titleColor = TeemoonColors.tint, titleMaxLines = 3, chevron = true,
                leading = { DownloadGlyph(rowIconTint()) }, modifier = Modifier.testTag("computer.download"))
            // the download is this card's one accent text; without it, this is still the quieter action
            InsetRow(KeyAddCopy.CHECK_AGAIN, onClick = onLookAgain, leading = { RefreshGlyph(rowIconTint()) }, modifier = Modifier.testTag("computer.lookAgain"))
        }
        model.whySaveIsGrey?.let { GroupFooter(it, modifier = Modifier.testTag("provider.whySaveIsGrey")) }
    } else if (model.fetchedModels.isNotEmpty()) {
        var all by remember { mutableStateOf(false) }
        SectionLabel("model")
        InsetGroup {
            downloads.here.forEach { d -> DownloadingModelRow(d) { downloads.onCancel(d.id) } }
            val first = model.shownModels(false, emptySet())
            // the picked one is always on the screen
            val shown = if (all) model.fetchedModels else if (first.any { it.id == model.model }) first else model.fetchedModels.filter { it.id == model.model } + first.take(2)
            shown.forEach { m -> ModelRow(m, selected = m.id == model.model, warm = m.id in model.loadedModelIDs, showTier = model.showsInlineTiers, onPick = { mutate { model.model = m.id; model.autofillPlaceLabel() } }, onDelete = null) }
            if (model.fetchedModels.size > 3) InsetRow(if (all) "fewer" else "all ${model.fetchedModels.size} models", onClick = { all = !all }, chevron = !all)
        }
    } else if (model.asksForModelByHand) {
        SectionLabel("model")
        InsetGroup { InsetField(model.model, { mutate { model.model = it; model.autofillPlaceLabel() } }, "model", monospace = true) }
    } else if (model.isEditing && model.model.isNotBlank()) {
        // a saved setup nobody has asked yet: the model it runs
        SectionLabel("model")
        InsetGroup { InsetRow(ModelCatalog.displayName(model.model).lowercase(), titleMaxLines = 2, trailing = { SelectedCheck() }, modifier = Modifier.testTag("form.savedModel")) }
    }
}

/** The pulls going to the server on the form. */
internal fun downloadsHere(model: AddEditProviderModel, all: List<OllamaDownloadCenter.Download>): List<OllamaDownloadCenter.Download> {
    val host = model.fullEndpointURL?.host ?: return emptyList()
    return all.filter { d -> runCatching { URI(d.baseUrl).host }.getOrNull() == host && !d.isFinished }
}

/**
 * Whether [title] fits between the way back ("cancel", or on a pushed page the round back button) and "save" in one line of the bar. It is centred on the screen, so the wider button counts
 * twice; in the panel it stands beside the back button. Where it doesn't (320 dp, or large text) the page opens with it instead, whole: "connect a comp…" named nothing.
 */
@Composable
internal fun titleFitsBar(title: String, pushed: Boolean): Boolean {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer(); val style = MaterialTheme.typography.titleMedium; val density = LocalDensity.current
    if (LocalPanelHeader.current) {
        val save = with(density) { measurer.measure("save", style).size.width.toDp() } + 32.dp
        val whole = measurer.measure(title, MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), softWrap = false).size.width
        return with(density) { whole.toDp() } <= PanelHeaderLayout.titleRoom(save)
    }
    val side = with(density) { measurer.measure(if (pushed) "save" else "cancel", style).size.width.toDp() } + 32.dp + 8.dp + 8.dp
    return with(density) { measurer.measure(title, style, softWrap = false).size.width.toDp() } <= androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp - side * 2
}
