// The 1.2.2 visual QA sweep's five layout bugs (the maintainer's call, 2026-12-19), each held by a layout assertion rather
// than a golden image: the unfolded wide composer's model chip, the held-send chip on a phone, the unfolded peekers, the
// not-sent row's retry ring and the Anthropic editor's endpoint field. Every theme the sweep caught (teemoon, mochi,
// sloth), light and dark. Before/after renders: proof/157/.
package ai.teemoon.app

import ai.teemoon.chat.HeldSendMachine
import ai.teemoon.chat.MessageEntity
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Each theme and mode the sweep rendered, switched in place inside one composition. */
internal val vqaLooks = listOf(Themes.TEEMOON, Themes.MOCHI, Themes.SLOW_SLOTH).flatMap { t -> listOf(t to false, t to true) }

internal fun SemanticsNodeInteraction.layout(): TextLayoutResult {
    val out = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
    return out.single()
}

private fun Rect.overlaps(o: Rect) = left < o.right && o.left < right && top < o.bottom && o.top < bottom

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w951dp-h669dp-xhdpi", application = android.app.Application::class)
class VqaUnfoldedLayoutTest {
    @get:Rule val rule = createComposeRule()
    private val f = TrustUi112Fixtures

    @Before fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null }

    @Composable private fun Chat(model: String) {
        val settled = remember { f.settled().second }
        val trust = remember { f.snapshot(incidents = false) }
        val vm = remember { ChatViewModel(provider = { settled }).apply {
            restore(listOf(MessageEntity("m1", "t4", "user", "what does the lease say about pets?", f.now - 60_000, isE2EE = true),
                MessageEntity("m2", "t4", "assistant", "Pets need written permission from the landlord.", f.now - 50_000, isE2EE = true)))
        } }
        ChatScreen(focusOnEmpty = false, vm = vm, title = "lease", trust = trust, hasProvider = true, onOpenSettings = {},
            webSearchState = WebSearchChipState.OFF, whereModel = model, wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {},
            pickImages = { _, _ -> emptyList() })
    }

    /** The unfolded chat (the sidebar shown, as the sweep drew it), in each look in turn; [check] runs on each. */
    private fun eachLook(model: String, folded: Boolean = false, check: (String) -> Unit) {
        var look by mutableStateOf(vqaLooks.first())
        rule.setContent {
            TeemoonTheme(theme = look.first, dark = look.second) {
                Surface(color = TeemoonColors.background, modifier = Modifier.fillMaxSize()) {
                    DuoPanes(SidebarFold(folded), DuoLayout.split(951f, null), list = {}, chat = { Chat(model) }, onNew = {})
                }
            }
        }
        for (l in vqaLooks) {
            look = l
            rule.waitForIdle()
            check("${l.first.id} ${if (l.second) "dark" else "light"}")
        }
    }

    private fun drawnModel(): String = rule.onNodeWithTag("chip.model", useUnmergedTree = true).layout().let { r ->
        val t = r.layoutInput.text.text
        if (r.lineCount > 0 && r.isLineEllipsized(0)) t.substring(0, r.getLineEnd(0, visibleEnd = true)) + "…" else t
    }

    /**
     * Bug 1: "GLM-5.1-FP8" in the wide composer, the sidebar shown or folded: whole, or cut in the middle, the head and the "FP8" that
     * tells it from its siblings, never "GLM-5.…".
     */
    @Test fun theWideRowKeepsTheModelsSuffix() = eachLook("GLM-5.1-FP8") { look -> assertMiddleCutOrWhole(look, "GLM-5.1-FP8", "GL", "FP8") }
    @Test fun theWideRowKeepsTheModelsSuffixWithTheSidebarFolded() = eachLook("GLM-5.1-FP8", folded = true) { look -> assertMiddleCutOrWhole(look, "GLM-5.1-FP8", "GL", "FP8") }

    /** Bug 1: a name that fits the chip is drawn whole. */
    @Test fun aNameThatFitsTheWideRowIsWhole() = eachLook("phi-4") { look -> assertEquals("$look: the wide composer's model chip", "phi-4", drawnModel()) }

    private fun assertMiddleCutOrWhole(look: String, name: String, head: String, tail: String) {
        val drawn = drawnModel()
        if (drawn == name) return
        assertTrue("$look: cut in the middle, the head kept: $drawn", drawn.startsWith(head) && "…" in drawn)
        assertTrue("$look: the suffix kept: $drawn", drawn.endsWith(tail))
        assertTrue("$look: no stray punctuation before the ellipsis: $drawn", !drawn.contains(".…") && !drawn.contains("-…"))
    }

    /** Bug 1: a name that truly can't fit is cut in the middle, so the suffix that tells models apart stays. */
    @Test fun aNameTooLongForTheWideRowIsCutInTheMiddle() = eachLook("deepseek-v4-flash-instruct-abliterated-preview-0915") { look ->
        val drawn = drawnModel()
        assertTrue("$look: cut, with an ellipsis: $drawn", "…" in drawn && drawn.length < "deepseek-v4-flash-instruct-abliterated-preview-0915".length + 1)
        assertTrue("$look: the suffix stays: $drawn", drawn.endsWith("915"))
        assertTrue("$look: the head stays: $drawn", drawn.startsWith("de"))
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xhdpi", application = android.app.Application::class)
class VqaPhoneLayoutTest {
    @get:Rule val rule = createComposeRule()

    private fun eachLook(content: @Composable () -> Unit, check: (String) -> Unit) {
        var look by mutableStateOf(vqaLooks.first())
        rule.setContent {
            TeemoonTheme(theme = look.first, dark = look.second) {
                Surface(color = TeemoonColors.background, modifier = Modifier.fillMaxSize()) { content() }
            }
        }
        for (l in vqaLooks) {
            look = l
            rule.waitForIdle()
            check("${l.first.id} ${if (l.second) "dark" else "light"}")
        }
    }

    /**
     * Bug 2: a downloading chip keeps the model's name whole. Since 1.2.2 a moving download is the ring, the name and the percent, with
     * no " · "; a parked one still says why in words, and those give way, their " · " always drawn clear of the name.
     */
    @Test fun theDownloadingChipKeepsTheNameWhole() = eachLook({
        Box(Modifier.fillMaxSize().padding(16.dp)) { WhereChip("gemma 4 e2b · tensor", "this phone", WhereLocality.PHONE, onClick = {}, progress = 0.37) }
    }) { look ->
        val name = rule.onNodeWithTag("chip.model", useUnmergedTree = true); val laid = name.layout()
        assertEquals("$look: the model's name", "gemma 4 e2b", laid.layoutInput.text.text); assertTrue("$look: whole", !laid.isLineEllipsized(0))
        val percent = rule.onNodeWithTag("chip.percent", useUnmergedTree = true).getBoundsInRoot()
        assertTrue("$look: the percent is clear of it", percent.left >= name.getBoundsInRoot().right)
    }

    @Test fun theParkedChipKeepsTheNameAndTheSeparator() = eachLook({
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Box(Modifier.weight(1f))
            Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {},
                whereChip = { io -> WhereChip("gemma 4 e2b", "this phone", WhereLocality.PHONE, onClick = {}, iconOnly = io, progress = 0.37, progressLabel = "waiting for wi-fi", modifier = Modifier.testTag("vqa.chip")) },
                webChip = { io -> WebSearchChip(WebSearchChipState.DISABLED, onClick = {}, iconOnly = io) })
        }
    }) { look ->
        val name = rule.onNodeWithTag("chip.model", useUnmergedTree = true)
        val nameLayout = name.layout()
        val nameDrawn = nameLayout.layoutInput.text.text.let { if (nameLayout.isLineEllipsized(0)) it.substring(0, nameLayout.getLineEnd(0, visibleEnd = true)) + "…" else it }
        assertEquals("$look: the model's name", "gemma 4 e2b", nameDrawn)
        val nameBox = name.getBoundsInRoot()
        val nameRight = nameBox.left.value * 2 + nameLayout.size.width
        val seps = rule.onAllNodes(hasText("·", substring = true) and hasAnyAncestor(hasTestTag("vqa.chip")), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("$look: a separator is drawn", seps.isNotEmpty())
        val sep = seps.first()
        val sepLayout = mutableListOf<TextLayoutResult>().also { sep.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
        val dot = sepLayout.layoutInput.text.text.indexOf('·')
        val dotBox = sepLayout.getBoundingBox(dot)
        val dotLeft = sep.boundsInRoot.left + dotBox.left
        val dotRight = sep.boundsInRoot.left + dotBox.right
        assertTrue("$look: the \" · \" is clear of the name (name drawn to $nameRight px, dot from $dotLeft px)", dotLeft >= nameRight)
        assertTrue("$look: the \" · \" is inside its own box, not clipped", dotRight <= sep.boundsInRoot.right + 0.5f && dotLeft >= sep.boundsInRoot.left - 0.5f)
        val status = rule.onAllNodes(hasText("wi-fi", substring = true) and hasAnyAncestor(hasTestTag("vqa.chip")), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("$look: the reason keeps its last word", status.isNotEmpty())
    }

    /** Bug 4: the not-sent row's retry ring sits clear of the bubble, never on its outline. */
    @Test fun theRetryRingSitsClearOfTheBubble() = eachLook({
        Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.End) {
            UserBubble("what does my blood test say about iron?", onRetry = {}, retryLabel = HeldSendMachine.Copy.retryOn("gemma"))
            NotSentNote(HeldSendMachine.Copy.NOT_SENT, onRemove = {})
        }
    }) { look ->
        val bubble = rule.onNode(hasText("what does my blood test say about iron?"), useUnmergedTree = true).getBoundsInRoot()
        val ring = rule.onNodeWithTag("chat.retry", useUnmergedTree = true).getBoundsInRoot()
        val note = rule.onNodeWithTag("chat.notSent", useUnmergedTree = true).getBoundsInRoot()
        val b = Rect(bubble.left.value, bubble.top.value, bubble.right.value, bubble.bottom.value)
        val r = Rect(ring.left.value, ring.top.value, ring.right.value, ring.bottom.value)
        val n = Rect(note.left.value, note.top.value, note.right.value, note.bottom.value)
        assertTrue("$look: the retry ring $r is clear of the bubble $b", !r.overlaps(b))
        assertTrue("$look: the retry ring $r is clear of the note $n", !r.overlaps(n))
    }

    /** Bug 5, seen on Anthropic's (its form wraps the address now; near.ai's is as long): the endpoint is drawn whole, or ends in an ellipsis; never cut mid-letter at the field's edge. */
    @Test fun theEndpointFieldNeverCutsItsValueMidLetter() = eachLook({
        Box(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            AddEditProviderScreen(remember { AddEditProviderModel(AddEditProviderModel.Mode.Edit(Provider.nearAI.copy(id = "a", endpoint = "https://cloud-api.near.ai/v1/messages"))) }, onDone = {}, focusOnOpen = false)
        }
    }) { look ->
        val value = "cloud-api.near.ai/v1/messages"
        val shown = rule.onAllNodesWithTag("provider.endpointShown", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
        val node = shown ?: rule.onNode(hasText(value), useUnmergedTree = true).fetchSemanticsNode()
        val r = mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
        val boxW = node.boundsInRoot.width
        val right = r.getLineRight(0)
        val whole = right <= boxW + 0.5f && !r.isLineEllipsized(0) && r.layoutInput.text.text == value
        val ellipsized = r.isLineEllipsized(0) && right <= boxW + 0.5f
        assertTrue("$look: the endpoint (drawn to $right px in a $boxW px box) is whole or ellipsized", whole || ellipsized)
        // the field itself still holds the whole value (it is what is edited and what TalkBack reads)
        rule.onNode(hasText(value), useUnmergedTree = true).assertExists()
    }
}

/** The pure rules under bugs 1 and 2. */
class VqaCutRulesTest {
    private fun fitsChars(n: Int): (String) -> Boolean = { it.length <= n }

    @Test fun aMiddleCutKeepsTheHeadAndTheSuffix() {
        assertEquals("GLM-5.1-FP8", ComposerPanel.middleCut("GLM-5.1-FP8", fits = fitsChars(11)))
        val cut = ComposerPanel.middleCut("GLM-5.1-FP8", fits = fitsChars(8))
        assertTrue(cut, cut.startsWith("GLM") && cut.endsWith("FP8") && "…" in cut)
        assertTrue("no separator beside the ellipsis: $cut", !Regex("[.\\-_:/ ]…|…[.\\-_:/ ]").containsMatchIn(cut))
        assertEquals("the floor: two each side", "de…15", ComposerPanel.middleCut("deepseek-v4-flash-preview-0915") { false })
        assertEquals("a progress keeps its number", true, ComposerPanel.middleCut("downloading 37%", fits = fitsChars(9)).endsWith("37%"))
        assertEquals("the progress cut keeps the whole number", "dow…37%", ComposerPanel.statusCut("downloading 37%", fitsChars(7)))
        assertEquals("the head shortens before the number goes", "do…37%", ComposerPanel.statusCut("downloading 37%", fitsChars(6)))
        assertEquals("at its narrowest, the number alone", "…100%", ComposerPanel.statusCut("downloading 100%") { false })
    }

    @Test fun theNameKeepsPriorityOverTheProgress() {
        // room for both whole
        assertEquals(ComposerPanel.NameFit(80, 100), ComposerPanel.fitNameAndStatus(200, 80, 30, 100, 30))
        // the progress gives way first, the name whole
        assertEquals(ComposerPanel.NameFit(80, 60), ComposerPanel.fitNameAndStatus(140, 80, 30, 100, 30))
        // short of the progress's floor, the name gives way, never under its own floor
        assertEquals(ComposerPanel.NameFit(70, 30), ComposerPanel.fitNameAndStatus(100, 80, 30, 100, 30))
        assertEquals(ComposerPanel.NameFit(30, 30), ComposerPanel.fitNameAndStatus(40, 80, 30, 100, 30))
    }
}
