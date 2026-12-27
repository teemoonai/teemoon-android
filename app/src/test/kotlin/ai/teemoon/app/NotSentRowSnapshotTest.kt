// Paparazzi baselines for the not-sent row (4a, M1; send-path review of the not-sent round, items 6 and 7): a phone-only question
// that is not held and not running, with its note, "retry on gemma" and "remove"; and one whose phone model can never run
// on this phone — the neutral line and "remove", no retry. Dark and light. The words are PENDING the maintainer.
package ai.teemoon.app

import ai.teemoon.chat.HeldSendMachine
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

abstract class NotSentRowLooks(private val light: Boolean) {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(DeviceConfig.PIXEL_5.copy(screenWidth = 320, screenHeight = 400, density = com.android.resources.Density.MEDIUM), light, null),
        theme = paparazziTheme(light))

    /** The row as TranscriptRow draws it for a not-sent question: the bubble, then its note and "remove" under it. */
    private fun row(line: String, retry: Boolean) {
        paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface { Column(Modifier.padding(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(bottom = 20.dp), horizontalAlignment = Alignment.End) {
                UserBubble("what does my blood test say about iron?", onRetry = if (retry) ({}) else null, retryLabel = HeldSendMachine.Copy.retryOn("gemma"))
                NotSentNote(line, onRemove = {})
            }
        } } } }
    }

    @Test fun notSent_retryOnTheModelAndRemove() = row(HeldSendMachine.Copy.NOT_SENT, retry = true)

    @Test fun notSent_aModelThatCanNeverRunHere() = row(HeldSendMachine.Copy.CANNOT_RUN, retry = false)

    /** the review's parity round: a phone reply no cloud request carries, with "kept on this phone" under it. */
    @Test fun keptOnPhone_underAPhoneReply() {
        paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface { Column(Modifier.padding(16.dp)) {
            AssistantMessageView(messageId = "a", content = "Low ferritin usually means your iron stores are low.", generatingTimeMs = null,
                isLLMRunning = false, streaming = false, sources = emptyList())
            KeptOnPhoneNote()
        } } } }
    }
}

class NotSentRowSnapshotTest : NotSentRowLooks(light = false)
class NotSentRowLightSnapshotTest : NotSentRowLooks(light = true)
