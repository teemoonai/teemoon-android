// ports: teemoon/Views/Settings/StartOverView.swift @ iOS port pending (1.3), teemoon/Views/Settings/SettingsView.swift @ iOS port pending (1.3) (the start-over row in its `#if PLAY` section)
// teemoon play only (#65), src/playOnly: never in the store build (PlayBuildGuardTest, tools/check_play_build.py).
package ai.teemoon.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException

/** The play build's words. Every one is DRAFT: the maintainer sets the final wording (iOS DRAFT_STRINGS.md, "Play build"). */
object StartOverCopy {
    /** DRAFT: the settings section header (Play only). */
    const val SECTION = "teemoon play"
    /** DRAFT: the settings row, the page title, the button and the confirm button. */
    const val TITLE = "start over"
    /** DRAFT: the toggle, on by default. */
    const val KEEP_TOGGLE = "keep downloaded gemma"
    /** DRAFT: the toggle's footer. */
    const val KEEP_FOOTER = "the model file stays on this phone, so first run can use it without downloading it again."
    /** DRAFT: the button's footer. */
    const val FOOTER = "deletes this app's chats, settings, keys and setups, and opens it as if just installed. only in teemoon play."
    /** DRAFT: the confirm's title. */
    const val CONFIRM_TITLE = "start over?"
    /** DRAFT: the confirm's message. The app quits; the wipe runs at the next launch. */
    const val CONFIRM_MESSAGE = "teemoon play closes. open it again and it starts from the first launch."
    /** Shipped: the app's cancel. */
    const val CANCEL = "cancel"
    /** DRAFT: the button's footer when the request could not be written. */
    fun failure(reason: String) = "couldn't start over: $reason"
}

/** StartOverView's state: the toggle, the confirm, a failure, and the fade before the app closes. */
class StartOverModel(keepGemma: Boolean = StartOver.KEEP_MODELS_BY_DEFAULT) {
    var keepGemma by mutableStateOf(keepGemma)
    var confirming by mutableStateOf(false)
        private set
    var failure by mutableStateOf<String?>(null)
        private set
    /** The screen fades out before the app closes, so the quit reads as the end of a step, not a crash. */
    var fading by mutableStateOf(false)
        private set
    val footer: String get() = failure ?: StartOverCopy.FOOTER

    fun ask() { confirming = true }
    fun cancel() { confirming = false }

    /** The confirm's "start over": [request] writes the marker. True once it is written, and the fade begins. */
    suspend fun confirm(request: suspend (keepModels: Boolean) -> Unit): Boolean {
        confirming = false
        return try {
            request(keepGemma)
            failure = null; fading = true; true
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            failure = StartOverCopy.failure(e.message ?: e.javaClass.simpleName); false
        }
    }
}

/** The settings root's "teemoon play" section (SettingsView's `#if PLAY` section): one row. */
@Composable
fun StartOverSettingsSection(onOpen: () -> Unit) {
    SectionLabel(StartOverCopy.SECTION)
    InsetGroup(dividerInset = 52.dp) {
        InsetRow(StartOverCopy.TITLE, onClick = onOpen, chevron = true, titleMaxLines = 2, modifier = Modifier.testTag("settings.startOver"),
            leading = { Icon(Icons.Filled.Refresh, null, tint = rowIconTint(), modifier = Modifier.size(20.dp)) })
    }
}

/** StartOverView: the toggle and its footer, the red button and its footer, the confirm, then the fade. */
@Composable
fun StartOverScreen(model: StartOverModel, onBack: () -> Unit, onConfirm: () -> Unit, onFaded: () -> Unit) {
    BackHandler(enabled = !model.fading, onBack = onBack)
    Box(Modifier.fillMaxSize()) {
        GroupedPage(header = { NavBar(StartOverCopy.TITLE, leading = { BackButton(onBack) }) }) {
            InsetGroup { ToggleInsetRow(StartOverCopy.KEEP_TOGGLE, model.keepGemma, { model.keepGemma = it }) }
            GroupFooter(StartOverCopy.KEEP_FOOTER)
            Spacer(Modifier.height(24.dp))
            InsetGroup { InsetRow(StartOverCopy.TITLE, titleColor = TeemoonColors.red, onClick = model::ask, modifier = Modifier.testTag("startOver.button")) }
            GroupFooter(model.footer)
        }
        val shade by animateFloatAsState(if (model.fading) 1f else 0f, tween(300), label = "startOver.fade",
            finishedListener = { if (model.fading) onFaded() })
        if (shade > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = shade)))
    }
    if (model.confirming) AlertFor(AlertSpec(StartOverCopy.CONFIRM_TITLE, StartOverCopy.CONFIRM_MESSAGE,
        listOf(StartOverCopy.TITLE to onConfirm, StartOverCopy.CANCEL to model::cancel), onDismiss = model::cancel, destructive = setOf(StartOverCopy.TITLE)))
}
