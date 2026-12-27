// android-first: iOS port pending (1.2.2)
//
// WHERE A SHEET ENDS (the emulator run of 2026-12-22): the real IosSheet and the real form, a field of it in use. Let go, a sheet
// ends at a resting height or closed, whatever scrolls, focuses or resizes meanwhile; only a finger moves it. Fake keys, a fake wire.
package ai.teemoon.app.motion

import ai.teemoon.app.AddEditProviderScreen
import ai.teemoon.app.FormOpener
import ai.teemoon.app.IosSheet
import ai.teemoon.app.LocalSheetLeaving
import ai.teemoon.app.Route
import ai.teemoon.app.SheetDetents
import ai.teemoon.app.SheetLeaving
import ai.teemoon.app.SheetPages
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.sheetTops
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.AddEditProviderModel.CustomStart
import ai.teemoon.providers.AddEditProviderModel.Mode
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * protects: a sheet let go ends at a resting height or closed, and a form at rest on screen saves (the emulator run of 2026-12-22: an
 * add-key form dragged down with its field in use parked half-way, 2 of 2, and "save" did nothing); a form really left saves nothing
 * (the maintainer's rule, 2026-12-22).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xhdpi", application = android.app.Application::class)
class SheetReleaseTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class Store : AddEditProviderModel.Store {
        override var providers: List<Provider> = emptyList()
        override var currentProviderID: String? = null
        override fun credential(provider: Provider) = ""
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) {}
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) {}
    }
    private val store = Store()
    private var checks = 0; private var answered = 0
    private val listed = EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("m1", "m1", "", "")))
    /** Held: a check waits for it. */
    private var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    /** The save's one check, whichever way this provider's key is checked. */
    private suspend fun <T> asked(answer: T): T { checks++; gate?.await() ?: delay(50); answered++; return answer }
    private val wire = EndpointProbe.Catalog(checkWireKey = { _, _ -> 400 to ByteArray(0) }, detectKind = { LocalServerKind.UNKNOWN }, listOllama = { listed }, listLMStudio = { listed }, liveCatalog = { _, _, _, _ -> listed },
        loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() }, validateKey = { _, _ -> asked(ProviderKeyValidator.ValidationResult.SUCCESS) },
        checkModels = { _, _, _ -> asked(listed) }, checkAttestation = { _, _ -> asked(200) }, checkKeyStatus = { _, _ -> asked(200) }, checkMessagesKey = { _, _ -> asked(200) })

    private var route by mutableStateOf<Route>(Route.Chat("t"))
    private var landscape by mutableStateOf(false)
    private var opener: Route = Route.Where
    private lateinit var model: AddEditProviderModel
    private var leaving: SheetLeaving? = null
    private val form = Route.AddPlace(Provider.nearAI.name, null)

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    /** MainActivity's Root in miniature: the one sheet, its pages, and the host's half of "left". The window turns as the activity's does. */
    private fun show(from: Route) {
        opener = from
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
        val parentOf: (Route) -> Route? = { r -> if (FormOpener.isForm(r)) FormOpener.parent(opener) else Route.Chat("t") }
        rule.setContent { TeemoonTheme(dark = false) { Box(Modifier.requiredSize(if (landscape) 915.dp else 411.dp, if (landscape) 411.dp else 915.dp).testTag("window")) {
            val top = FormOpener.sheetA(route); var shown by remember { mutableStateOf<Route>(form) }; top?.let { shown = it }
            IosSheet(visible = top != null, tops = sheetTops(top, whereFirstRun = false, fontScale = 1f), onDismiss = { route = Route.Chat("t") }, grabber = false, containerColor = Color.LightGray) {
                leaving = LocalSheetLeaving.current
                SheetPages(top ?: shown, parentOf, seeking = false, progress = 0f) { page ->
                    if (!FormOpener.isForm(page)) Box(Modifier.fillMaxSize().testTag("where.page"))
                    else {
                        val m = remember(page) { AddEditProviderModel(Mode.Add, initialKey = "sk-9f2TESTtestTESTtestTESTc81a", initialPreset = Provider.nearAI).also { it.store = store; it.probeCatalog = wire; model = it } }
                        val gone = route != page || LocalSheetLeaving.current?.now == true
                        SideEffect { if (gone) m.leave() else m.returned() }
                        AddEditProviderScreen(m, onDone = { route = Route.Chat("t") }, onCancel = { route = parentOf(page)!! }, focusOnOpen = false, pushed = opener !is Route.Chat, advancedOpen = true, isShown = { route == page })
                    }
                }
            }
        } } }
        step(200)
        if (from !is Route.Chat) { rule.runOnUiThread { route = from }; step(1_500) }
        rule.runOnUiThread { route = form }; step(1_500)
        assertEquals("precondition: the form at full height", SheetDetents.LARGE, top(), 0.01f)
    }

    private fun up() = rule.onAllNodesWithTag("sheet").fetchSemanticsNodes().isNotEmpty()
    private fun top() = rule.onNodeWithTag("sheet").fetchSemanticsNode().boundsInRoot.let { it.top - rule.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot.top } /
        rule.onNodeWithTag("window").fetchSemanticsNode().size.height
    private fun useTheField() {
        rule.onNode(hasSetTextAction() and (hasTestTag("form.address") or hasAnyAncestor(hasTestTag("form.address")))).requestFocus(); step(600)
        assertEquals("precondition: the field is in use", 1, rule.onAllNodes(isFocused()).fetchSemanticsNodes().size)
    }
    private val keyboard by lazy { ScriptedKeyboard(rule.activity, heightDp = 300f) }
    private fun keyboardUp() { keyboard.show(atMs = 0); for (ms in 0L..400L step 16) { keyboard.apply(ms); step(16) }; step(400) }

    /** The sheet dragged by its header to [share] of the window's height and let go at rest: no fling. */
    private fun drag(share: Float, release: Boolean = true, grabAt: Float = 30f) {
        val h = rule.onNodeWithTag("window").fetchSemanticsNode().size.height; val y0 = top() * h + grabAt; val y1 = share * h + grabAt
        val x = rule.onNodeWithTag("window").fetchSemanticsNode().size.width / 2f
        rule.onNodeWithTag("window").performTouchInput { down(Offset(x, y0)) }
        for (i in 1..20) { rule.onNodeWithTag("window").performTouchInput { moveTo(Offset(x, y0 + (y1 - y0) * i / 20)) }; step(16) }
        rule.onNodeWithTag("window").performTouchInput { advanceEventTime(200); moveTo(Offset(x, y1)) }
        if (release) lift()
    }
    private fun lift() = rule.onNodeWithTag("window").performTouchInput { advanceEventTime(200); up() }

    /** The invariant: closed (told so, nothing saved since), or at a resting height with a form that saves. */
    private fun assertAtRestOrClosed(where: String, vararg resting: Float) {
        step(3_000)
        if (!up()) { assertTrue("$where: gone, and the host was not told", route is Route.Chat); return }
        val at = top()
        assertTrue("$where: the sheet is parked at $at of the screen", resting.any { kotlin.math.abs(it - at) < 0.01f })
        assertFalse("$where: at rest on screen, it reads as leaving", leaving!!.now)
        if (route != form) return
        val before = checks
        rule.onNodeWithTag("provider.save").performClick(); step(3_000)
        assertTrue("$where: \"save\" on a form at rest asked nothing", checks > before)
        assertEquals("$where: \"save\" on a form at rest saved nothing", 1, store.providers.size)
    }

    // ── let go to leave, a field in use

    private fun leaves(from: Route, keyboardUp: Boolean) {
        show(from); useTheField(); if (keyboardUp) keyboardUp()
        drag(0.7f); step(100)
        assertTrue("precondition: let go to leave", leaving!!.now)
        step(3_000)
        assertFalse("a sheet let go to leave is still up, parked at ${if (up()) top() else 1f} of the screen", up())
        assertTrue(route is Route.Chat); assertTrue(store.providers.isEmpty())
    }
    @Test fun thePageOfASheetLetGoWithItsFieldInUseLeaves() = leaves(Route.Where, keyboardUp = false)
    @Test fun thePageOfASheetLetGoWithTheKeyboardUpLeaves() = leaves(Route.Where, keyboardUp = true)
    @Test fun theChatsOwnFormLetGoWithItsFieldInUseLeaves() = leaves(Route.Chat("t"), keyboardUp = false)
    @Test fun theChatsOwnFormLetGoWithTheKeyboardUpLeaves() = leaves(Route.Chat("t"), keyboardUp = true)

    /** Dragged by the form itself, not its header: the page's own scroll hands the sheet the finger's pull. */
    @Test fun aFormPulledDownByItsContentWithItsFieldInUseLeaves() {
        show(Route.Where); useTheField()
        drag(0.75f, grabAt = 420f); assertTrue("precondition: the content's drag moved the sheet", top() > 0.4f)
        step(3_000); assertFalse("parked at ${if (up()) top() else 1f}", up()); assertTrue(route is Route.Chat)
    }

    /** Its save's check answers while it slides away with its field in use: nothing is saved. */
    @Test fun aLateAnswerToAFormLeftWithItsFieldInUseSavesNothing() {
        show(Route.Where); useTheField(); val held = kotlinx.coroutines.CompletableDeferred<Unit>().also { gate = it }
        rule.onNodeWithTag("provider.save").performClick(); step(48)
        assertTrue("precondition: the check is out", model.checkingKeyForSave)
        drag(0.7f); assertTrue(model.left); step(64)
        held.complete(Unit); step(64)
        assertTrue("precondition: it answered during the slide", up() && answered > 0)
        step(3_000)
        assertFalse(up()); assertTrue("saved after its sheet was let go to leave", store.providers.isEmpty())
    }

    // ── what moves meanwhile

    /** The keyboard goes down, or comes up, during the slide. */
    @Test fun theKeyboardMovingDuringTheSlideNeverParksIt() {
        show(Route.Where); useTheField(); keyboardUp(); drag(0.6f)
        keyboard.hide(atMs = 0); for (ms in 0L..400L step 16) { keyboard.apply(ms); step(16) }
        assertAtRestOrClosed("keyboard down in the slide", SheetDetents.LARGE)
    }
    @Test fun aDragThatSpringsBackWithTheKeyboardComingUpRestsAndSaves() {
        show(Route.Where); useTheField(); drag(0.3f)
        keyboard.show(atMs = 0); for (ms in 0L..400L step 16) { keyboard.apply(ms); step(16) }
        assertAtRestOrClosed("keyboard up in the spring back", SheetDetents.LARGE); assertEquals(1, store.providers.size)
    }

    /** Back during the slide: the page that opened the form, at its own height, and the next form opened from it saves. */
    @Test fun backDuringTheSlideComesToRestAndTheNextFormSaves() {
        show(Route.Where); useTheField(); drag(0.7f); step(64)
        rule.runOnUiThread { route = Route.Where }
        assertAtRestOrClosed("back in the slide", SheetDetents.WHERE)
        assertTrue("precondition: the where sheet stayed", up())
        assertTrue("the form that was left can still save", model.left)
        rule.runOnUiThread { route = form }
        assertAtRestOrClosed("the next form", SheetDetents.LARGE); assertEquals(1, store.providers.size)
    }

    /** The phone turned during the slide, during the spring back, and at rest. */
    @Test fun turningDuringTheSlideStillLeaves() {
        show(Route.Chat("t")); useTheField(); drag(0.7f); step(64)
        rule.runOnUiThread { landscape = true }; step(3_000)
        assertFalse("let go to leave, then turned: parked at ${if (up()) top() else 1f}", up()); assertTrue(route is Route.Chat)
    }
    @Test fun turningDuringTheSpringBackAndAtRestKeepsItsHeight() {
        show(Route.Chat("t")); useTheField(); drag(0.3f); step(48)
        rule.runOnUiThread { landscape = true }; step(3_000)
        assertEquals("turned in the spring back", SheetDetents.LARGE, top(), 0.01f)
        rule.runOnUiThread { landscape = false }; step(3_000)
        assertEquals("turned at rest", SheetDetents.LARGE, top(), 0.01f)
        assertAtRestOrClosed("turned twice", SheetDetents.LARGE); assertEquals(1, store.providers.size)
    }

    /** Caught by a finger on its way out it has not left, from the catch: a save's check out then still saves nothing it was told to drop. */
    @Test fun aSheetCaughtOnItsWayOutHasNotLeftWhileTheFingerHoldsIt() {
        show(Route.Where); useTheField(); drag(0.6f); assertTrue(leaving!!.now); step(32)
        drag(0.3f, release = false)
        assertFalse("held by a finger, it reads as leaving", leaving!!.now)
        val held = top(); step(1_000)
        assertEquals("only the finger moves it", held, top(), 0.002f)
        lift(); assertAtRestOrClosed("caught and put back", SheetDetents.LARGE); assertEquals(1, store.providers.size)
    }

    // ── a sheet with a half height, a field in it

    private fun half(share: Float): Boolean {
        var open by mutableStateOf(true); var text by mutableStateOf("")
        rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme(dark = false) { Box(Modifier.fillMaxSize().testTag("window")) {
            IosSheet(visible = open, tops = listOf(SheetDetents.MEDIUM, SheetDetents.LARGE), onDismiss = { open = false }, grabber = true, containerColor = Color.LightGray, atRest = true) {
                leaving = LocalSheetLeaving.current
                Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
                    Spacer(Modifier.height(260.dp)); BasicTextField(text, { text = it }, Modifier.height(40.dp).testTag("field")); Spacer(Modifier.height(900.dp))
                }
            }
        } } }
        step(200); rule.onNodeWithTag("field").requestFocus(); step(600)
        assertEquals("a field taking focus moved the sheet", SheetDetents.MEDIUM, top(), 0.01f)
        drag(share); step(3_000)
        if (open) { val at = top(); assertTrue("parked at $at", listOf(SheetDetents.MEDIUM, SheetDetents.LARGE).any { kotlin.math.abs(it - at) < 0.01f }); assertFalse(leaving!!.now) }
        return open
    }
    @Test fun aHalfHeightSheetLetGoToLeaveWithItsFieldInUseLeaves() = assertFalse(half(0.85f))
    @Test fun aHalfHeightSheetSpringingBackWithItsFieldInUseRests() = assertTrue(half(0.6f))
}
