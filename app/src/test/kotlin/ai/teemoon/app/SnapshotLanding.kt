// The chat as a Paparazzi snapshot draws it: the open's landing window off (LocalLandingWindow). Under Paparazzi that
// window's delay(50) resumes on wall-clock time while the frame renders, so a slow machine (CI's 2-core runner, a loaded
// Mac) caught the transcript scrolled further than a quiet one (CI run 46794375603; fix/120-snapshot-landing). Every
// snapshot that draws ChatScreen, directly or in the appearance grid's miniatures, wraps its content here.
//
// AND Compose's main UI dispatcher revived before the frame (fix/120-ci-scroll). With no LocalTranscriptChrome pin (the
// largest-text chats, every appearance-grid miniature) the title block's and the composer inset's heights are written
// from onGloballyPositioned, and only the recomposition after that write pads the transcript. That recomposition waits
// for a frame from AndroidUiDispatcher.Main (the Recomposer's clock is AndroidUiFrameClock, which always posts through
// it), and Main is ONE object for the whole test JVM, while every Paparazzi test has its own layoutlib session. Its
// posts die with a session: the session's Handler queue and Choreographer callbacks are cleared at teardown, and a post
// made with no session current is dropped (Handler_Delegate.sendMessageAtTime returns true and queues nothing). The
// dispatcher's scheduledFrameDispatch / scheduledTrampolineDispatch then stay true, it never posts again, and no
// Paparazzi test after it gets a second composition. CI's full run (one JVM, the runner's file order) reached that state
// before these tests every time; the Mac's filtered runs did not. Every later snapshot drew the FIRST composition: the
// transcript padded under a 0 px title, 63 px too high at the largest text (CI run 47019336086, gate and theme-sweep:
// ten goldens). SnapshotNotifierWedge puts the dispatcher in that state on purpose, and the Mac then drew CI's four chat
// frames pixel for pixel; a filtered Mac run of these ten classes that began with a test ending in that state drew all
// ten CI frames. So the wrapper revives the dispatcher as the content is first composed, before the measure that needs
// it, and the frame is the settled one whatever state the JVM is in (SnapshotSettleTest).
package ai.teemoon.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember

@Composable
internal fun SnapshotLanding(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalLandingWindow provides false) {
        remember { SnapshotNotifierWedge.revive() }
        content()
    }
