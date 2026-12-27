// The two steps of "autodetect keys" as the app has them (MainActivity): the paste card on a page, then what it found on the next one.
package ai.teemoon.app.motion

import ai.teemoon.app.AddKeysScreen
import ai.teemoon.app.GroupedPage
import ai.teemoon.app.KeyPasteCard
import ai.teemoon.providers.AddKeysModel
import ai.teemoon.providers.KeyPaste
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

@Composable
internal fun PastePages(model: AddKeysModel, onDone: () -> Unit = {}, isShown: () -> Boolean = { true }) {
    var on by remember { mutableStateOf(false) }
    val pasted = remember { arrayOfNulls<KeyPaste.Layout>(1) }
    if (!on) GroupedPage { KeyPasteCard({ pasted[0] = it; on = true }, isShown) }
    else AddKeysScreen(model, onDone = onDone, onBack = { on = false }, handed = { pasted[0].also { pasted[0] = null } }, isShown = isShown)
}
