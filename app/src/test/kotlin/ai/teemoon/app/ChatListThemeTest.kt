// The chats list is themed as settings is (the maintainer via pm 2026-12-06: "the chat list looks half themed"; iOS,
// ChatListThemeTests). A row's title is in the theme's body font at a settings row label's weight, size and ink; its
// preview and date in the body font and the theme's secondary ink (ink2), as a settings row's value; a date bucket's
// header in settings' own header style (SectionLabel, lowercase), never a small uppercase label of its own; the row's
// divider starts where its text does, as a settings group's does. Measured on the RENDERED text of both screens, side
// by side, in three themes (teemoon, mochi, nap cat), light and dark. The trust text, the exposure capsule and the search
// field are not measured here: they keep their own styling.
package ai.teemoon.app

import ai.teemoon.chat.ThreadEntity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class ChatListThemeTest {
    @get:Rule val rule = createComposeRule()

    private val now = 1_756_900_000_000L
    private val threads = listOf(ThreadEntity("t1", "packing list for lisbon", now - 60_000), ThreadEntity("t2", "rewrite my cover letter", now - 120_000))
    private val previews = mapOf("t1" to "a mock reply.", "t2" to "a second reply.")
    private val themes = listOf(Themes.TEEMOON, Themes.MOCHI, Themes.NAP_CAT)

    private fun SemanticsNode.style(): TextStyle {
        val out = mutableListOf<TextLayoutResult>()
        check(config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)) { "no text layout on $this" }
        return out.single().layoutInput.style
    }
    private fun under(tag: String) = hasAnyAncestor(hasTestTag(tag))
    private fun text(t: String, tag: String) = rule.onAllNodes(hasText(t) and under(tag), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
    private data class Face(val family: Any?, val weight: Any?, val size: Any?, val color: Any?)
    private fun TextStyle.face() = Face(fontFamily, fontWeight, fontSize, color)
    private fun TextStyle.inkAndFamily() = fontFamily to color

    @Test fun theChatsListIsThemedAsSettingsInThreeThemesLightAndDark() {
        var case by mutableStateOf(themes.first() to true)
        rule.setContent {
            TeemoonTheme(theme = case.first, dark = case.second) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).testTag("side.chats")) {
                        ThreadsScreen(threads, onOpen = {}, onNew = {}, onClose = {}, previews = previews, nowMs = { now })
                    }
                    Box(Modifier.weight(1f).testTag("side.settings")) {
                        SettingsRootScreen(managedCount = 1, developerMode = false, onSetDeveloperMode = {}, onOpenAppearance = {}, onOpenChats = {},
                            onOpenSearch = {}, onOpenPlaces = {}, onOpenCredits = {}, onBack = {})
                    }
                }
            }
        }
        val bucket = ChatListBuckets.sections(threads, searching = false, nowMs = now).first().title
        val date = ChatListBuckets.compactTime(threads[0].timestamp, DateBucket.of(threads[0].timestamp, now))
        val density = rule.density
        val wrong = themes.flatMap { t -> listOf(true, false).map { t to it } }.flatMap { c ->
            case = c; rule.waitForIdle()
            val name = "${c.first.id.stored} ${if (c.second) "dark" else "light"}"
            val out = mutableListOf<String>()
            // settings' references: a row label, a row's secondary value, a section header
            val label = text("appearance", "side.settings")!!
            val value = text(placesSummary(1), "side.settings")!!
            val header = text("you", "side.settings")!!
            // the chats list's row and header
            val title = text(threads[0].title!!, "side.chats")
            val preview = text(previews.getValue("t1"), "side.chats")
            val dateNode = text(date, "side.chats")
            val bucketNode = rule.onAllNodes(under("side.chats") and SemanticsMatcher("the '$bucket' header in any case") { n ->
                n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }?.any { it.text.equals(bucket, ignoreCase = true) } == true
            }, useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            if (title == null || preview == null || dateNode == null || bucketNode == null) return@flatMap listOf("$name: a row part is not drawn")

            if (title.style().face() != label.style().face()) out += "$name: title ${title.style().face()} ≠ settings label ${label.style().face()}"
            if (preview.style().inkAndFamily() != value.style().inkAndFamily()) out += "$name: preview ${preview.style().inkAndFamily()} ≠ settings value ${value.style().inkAndFamily()}"
            if (dateNode.style().inkAndFamily() != value.style().inkAndFamily()) out += "$name: date ${dateNode.style().inkAndFamily()} ≠ settings value ${value.style().inkAndFamily()}"
            val shown = bucketNode.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString { it.text }
            if (shown != bucket.lowercase()) out += "$name: header drawn as '$shown', settings draws its headers lowercase"
            if (bucketNode.style().face() != header.style().face()) out += "$name: header ${bucketNode.style().face()} ≠ settings header ${header.style().face()}"
            if (bucketNode.boundsInRoot.left != header.boundsInRoot.left) out += "$name: header starts at ${bucketNode.boundsInRoot.left}px, settings' at ${header.boundsInRoot.left}px"

            // the row's divider starts at its text, 0.5dp of the separator, as a settings group's (InsetGroup, 16dp in)
            val divider = rule.onAllNodes(hasTestTag("threads.rowDivider") and under("side.chats"), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            if (divider == null) out += "$name: no row divider drawn"
            else {
                if (divider.boundsInRoot.left != title.boundsInRoot.left) out += "$name: divider starts at ${divider.boundsInRoot.left}px, the text at ${title.boundsInRoot.left}px"
                val thick = with(density) { 0.5.dp.roundToPx() }.toFloat()   // settings' 0.5dp stroke, as a layout rounds it
                if (divider.boundsInRoot.height != thick) out += "$name: divider is ${divider.boundsInRoot.height}px, a 0.5dp line is ${thick}px"
            }
            out
        }
        assertEquals("the chats list differs from settings", emptyList<String>(), wrong)
    }
}
