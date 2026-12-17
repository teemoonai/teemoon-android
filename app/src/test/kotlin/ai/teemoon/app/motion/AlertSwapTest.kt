// pm 2026-12-09, match iOS: the eight Material AlertDialogs become AlertFor (ProductAlert on iOS), a mechanical container
// swap. Each keeps its title, message, labels, red delete (or none), and what an outside tap or back does. Material put the
// confirm trailing and the dismiss leading, and stacked the confirm on top; AlertFor stacks the actions in that stacked
// order, as every AlertFor in the app does (the action above "cancel" / "keep"). Robolectric: the motion package's own JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.AlertFor
import ai.teemoon.app.AlertSpec
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThreadsAlerts
import ai.teemoon.app.WhereAlerts
import ai.teemoon.app.deleteAllChatsAlert
import ai.teemoon.app.placeDeleteAlert
import ai.teemoon.app.storeFailureAlert

import ai.teemoon.chat.ExposureFilterCopy
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class AlertSwapTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var acted = mutableListOf<String>()
    private fun on(tag: String): () -> Unit = { acted += tag }

    /** The Material originals, read off b317f005: title, message, labels (confirm, then dismiss), the red ones, and the label an outside tap / back stands for. */
    private data class Was(val name: String, val spec: AlertSpec, val title: String, val message: String, val labels: List<String>, val red: Set<String>, val dismissIs: String)

    private fun all(): List<Was> = listOf(
        Was("chats: delete these", ThreadsAlerts.deleteMany(3, on("delete"), on("cancel")), ExposureFilterCopy.deleteTitle(3), ExposureFilterCopy.deleteMessage(3),
            listOf(ExposureFilterCopy.DELETE, ExposureFilterCopy.CANCEL), setOf(ExposureFilterCopy.DELETE), "cancel"),
        Was("chats: delete this chat", ThreadsAlerts.deleteChat(on("delete"), on("cancel")), "delete this chat?", "this conversation is removed from this device. it cannot be undone.",
            listOf("delete", "cancel"), setOf("delete"), "cancel"),
        Was("places: delete", placeDeleteAlert("home ollama", "msg", on("delete"), on("keep")), "delete home ollama?", "msg", listOf("delete", "keep"), setOf("delete"), "keep"),
        Was("store failure", storeFailureAlert("boom", on("ok")), "couldn't open your conversations",
            "your chat history is still on this device — nothing was deleted — but this build couldn't open it, so it is running without history. error: boom", listOf("ok"), emptySet(), "ok"),
        Was("where: delete from server", WhereAlerts.deleteFromServer("qwen3:8b", "ollama", on("delete"), on("keep")), "delete qwen3:8b from that machine?",
            "removes the weights from ollama. teemoon can pull it again, which downloads it to the machine from scratch.", listOf("delete", "keep"), emptySet(), "keep"),
        Was("where: delete weights", WhereAlerts.deleteWeights("gemma", "2.1 GB", on("delete"), on("keep")), "delete gemma?",
            "frees 2.1 GB. it moves back to get, and you can download it again.", listOf("delete", "keep"), emptySet(), "keep"),
        Was("where: delete failed", WhereAlerts.deleteFailure("disk busy", on("ok")), "couldn't delete", "disk busy", listOf("ok"), emptySet(), "ok"),
        Was("chats settings: delete all", deleteAllChatsAlert(on("delete"), on("cancel")), "are you sure?", "", listOf("delete", "cancel"), setOf("delete"), "cancel"),
    )

    @Test fun eachSpecKeepsItsWordsLabelsRedAndDismiss() {
        for (w in all()) {
            assertEquals(w.name, w.title, w.spec.title)
            assertEquals(w.name, w.message, w.spec.message)
            assertEquals(w.name, w.labels, w.spec.actions.map { it.first })
            assertEquals(w.name, w.red, w.spec.destructive)
            acted.clear(); w.spec.onDismiss(); assertEquals("${w.name}: an outside tap / back", listOf(w.dismissIs), acted)
            for ((label, act) in w.spec.actions) { acted.clear(); act(); assertEquals("${w.name}: $label", 1, acted.size) }
        }
    }

    @Test fun eachIsDrawnAsAnIosAlertWithItsLabelsStackedInOrder() {
        val cases = all()
        var current by mutableStateOf(cases.first())
        rule.setContent { TeemoonTheme { AlertFor(current.spec) } }
        for (w in cases) {
            rule.runOnIdle { current = w }
            rule.waitForIdle()
            rule.onNodeWithTag("iosAlert").assertExists("${w.name}: an IosAlert card")
            val tops = w.labels.map { l -> rule.onNode(hasText(l) and hasAnyAncestor(hasTestTag("iosAlert"))).fetchSemanticsNode().boundsInRoot.top }
            assertTrue("${w.name}: ${w.labels} top to bottom, at $tops", tops.zipWithNext().all { (a, b) -> a < b })
        }
        // a tap still acts
        rule.runOnIdle { current = cases.first(); acted.clear() }
        rule.waitForIdle()
        rule.onNode(hasText(ExposureFilterCopy.DELETE) and hasAnyAncestor(hasTestTag("iosAlert"))).performClick()
        rule.runOnIdle { assertEquals(listOf("delete"), acted) }
    }
}
