// ports: teemoon/Views/Chat/WebSearchOffer.swift (iOS v1.3.0),
//        teemoon/Views/Settings/SearchSettingsView.swift (iOS v1.3.0; KeyCheckCopy only)
package ai.teemoon.app

import ai.teemoon.inference.BraveWebSearchTool
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What each key-check outcome says. Every non-valid outcome except REJECTED says the key is SAVED: an unreachable Brave is not a bad key. */
object KeyCheckCopy {
    fun message(check: BraveWebSearchTool.KeyCheckResult): String = when (check.kind) {
        BraveWebSearchTool.KeyCheck.VALID -> "brave accepted this key"
        BraveWebSearchTool.KeyCheck.REJECTED -> "brave didn't recognise this key. check for a missing character or a stray space — and that it's a search api key, not one from another brave product."
        BraveWebSearchTool.KeyCheck.OUT_OF_CREDIT -> "this key is real but has no credit left this month. it's saved; searches will work again when brave resets, or sooner if you raise the limit in their dashboard."
        BraveWebSearchTool.KeyCheck.UNREACHABLE -> "couldn't reach brave, so the key hasn't been checked. it's saved — this usually means no connection."
        BraveWebSearchTool.KeyCheck.BRAVE_UNAVAILABLE -> "brave's api returned an error (${check.status ?: "?"}), so the key hasn't been checked. it's saved; this is on their side."
    }
}

/**
 * The offer's corners as iOS draws them (pm 2026-12-09, match iOS; teemoon-ios 424e4640 WebSearchOffer.swift): the card a
 * 16 pt continuous rectangle (:289), the paste row 10 pt continuous (:149). The card was Material's Card at its default shape,
 * a circular 12. Only the shapes: the colours stay as they were (iOS's differ: see the commit). RadiiIosTest holds them.
 */
object WebSearchOfferLayout {
    val CARD = 16.dp
    val PASTE_ROW = 10.dp
    fun cardShape(): androidx.compose.ui.graphics.Shape = ContinuousCornerShape(CARD)
    fun pasteRowShape(): androidx.compose.ui.graphics.Shape = ContinuousCornerShape(PASTE_ROW)
}

const val BRAVE_SIGNUP_URL = "https://brave.com/search/api/"

/**
 * The card under an answer the model wanted the web for. The answer stands;
 * the card explains it. Paste-only, as on iOS: a key is never typed into a chat.
 */
@Composable
internal fun WebSearchOffer(
    query: String,
    onDismiss: () -> Unit = {},
    /** The key's check and how far it is ([ChatViewModel.offerKey]). */
    run: KeyOfferRun = remember { KeyOfferRun(verify = { BraveWebSearchTool.checkKey(it) }, onAccepted = {}) },
    onPaste: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val key = run.key; val result = run.result; val checking = run.checking; val accepted = run.accepted
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboard.current

    Card(modifier.fillMaxWidth().testTag("chat.webOffer"), shape = WebSearchOfferLayout.cardShape()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("TO ANSWER THIS", style = MaterialTheme.typography.labelSmall, color = TeemoonColors.secondaryLabel,
                    modifier = Modifier.weight(1f)) // the label wraps at large text; "dismiss" broke inside the word
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("chat.webOffer.dismiss")) { Text("dismiss") }
            }
            Text("turn on web search", style = MaterialTheme.typography.titleMedium)
            Text(
                "the model searches when it needs to (e.g. “$query”). needs a brave account with a card on file. you get \$5 of free credit per month (about 1,000 searches); extra queries bill your card. setup takes a few minutes on their site.",
                style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
            Button(onClick = { uriHandler.openUri(BRAVE_SIGNUP_URL) }, modifier = Modifier.fillMaxWidth().testTag("chat.webOffer.getKey")) { Text("get a key ↗") }
            Row(Modifier.fillMaxWidth().clip(WebSearchOfferLayout.pasteRowShape()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (key.isEmpty()) "paste key" else maskedKey(key),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (key.isEmpty()) TeemoonColors.secondaryLabel else TeemoonColors.label,
                    maxLines = 1, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    scope.launch {
                        val pasted = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString() ?: return@launch
                        onPaste(pasted.trim())
                    }
                }, modifier = Modifier.testTag("chat.webOffer.paste")) { Text("paste") }
            }
            run.refusal?.line?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.red, modifier = Modifier.testTag("chat.webOffer.notTaken")) }
            when {
                accepted -> Text("✓ brave accepted this key — asking again now", style = MaterialTheme.typography.bodySmall, color = TeemoonColors.tint)
                checking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
                    EllipsisText("checking with brave…", style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
                }
                result != null && result.kind != BraveWebSearchTool.KeyCheck.VALID -> Text(
                    KeyCheckCopy.message(result), style = MaterialTheme.typography.bodySmall,
                    color = if (result.kind == BraveWebSearchTool.KeyCheck.REJECTED) TeemoonColors.red else TeemoonColors.secondaryLabel)
            }
            Text("privacy: brave sees only the search terms, never your conversation.", style = MaterialTheme.typography.labelSmall, color = TeemoonColors.secondaryLabel)
        }
    }
}

/** Enough of a key to recognise it, never enough to reuse it ([ai.teemoon.providers.KeyMask], as every screen draws one). */
fun maskedKey(key: String): String = ai.teemoon.providers.KeyMask.masked(key)

/**
 * One key check at a time, each answering for its own key (pm sweep 2026-11-06). The card's state read the key field
 * 1.7 s after key A's VALID — by then key B, pasted meanwhile and never accepted by Brave, was the one saved — and a
 * second VALID handed a key over twice. A check that a newer one superseded writes nothing; an accepted key is handed
 * over once, and only if it is still the one on the card after the pause.
 */
internal class KeyOfferRun(
    private val verify: suspend (String) -> BraveWebSearchTool.KeyCheckResult,
    private val onAccepted: (String) -> Unit,
    /** Long enough to read "accepted", short enough that the re-ask feels like a consequence. */
    private val pause: suspend () -> Unit = { delay(1700) },
) {
    var key by mutableStateOf(""); private set
    var result by mutableStateOf<BraveWebSearchTool.KeyCheckResult?>(null); private set
    var checking by mutableStateOf(false); private set
    var accepted by mutableStateOf(false); private set
    private var run = 0
    private var handedOver: String? = null

    /** What was pasted is not Brave's one key: not kept, not sent. What the app says of it, null where it has no words. */
    var refusal by mutableStateOf<ai.teemoon.providers.KeyEntry.Read.Refused?>(null); private set

    suspend fun check(pasted: String) {
        refusal = null
        val candidate = when (val read = ai.teemoon.providers.KeyEntry.read(pasted, ai.teemoon.providers.KeyEntry.Place.webSearch)) {
            is ai.teemoon.providers.KeyEntry.Read.Key -> read.key
            is ai.teemoon.providers.KeyEntry.Read.Refused -> { refusal = read; return }
            ai.teemoon.providers.KeyEntry.Read.Empty -> return
        }
        val mine = ++run
        key = candidate; result = null; accepted = false; checking = true
        val outcome = verify(candidate)
        if (mine != run) return
        result = outcome; checking = false
        if (outcome.kind != BraveWebSearchTool.KeyCheck.VALID) return
        accepted = true
        pause()
        if (mine != run || handedOver == candidate) return
        handedOver = candidate
        onAccepted(candidate)
    }
}
