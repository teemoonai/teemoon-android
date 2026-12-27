// android-first: iOS port pending (1.2.2)
//
// ONE SHEET AT A TIME (the maintainer's call, 2026-12-22): a form is a page pushed into the sheet that is already up. The real sheet, page
// host and rules (FormOpener, sheetTops, pageSwap) with a small stand-in for MainActivity's Root: the where sheet at its resting height,
// a form pushed on it. Fake keys, a fake wire.
package ai.teemoon.app.motion

import ai.teemoon.app.AddEditProviderScreen
import ai.teemoon.app.FormOpener
import ai.teemoon.app.IosSheet
import ai.teemoon.app.LocalSheetLeaving
import ai.teemoon.app.Route
import ai.teemoon.app.SheetDetents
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
import ai.teemoon.providers.Provider.WireFormat
import ai.teemoon.providers.ProviderKeyValidator
import ai.teemoon.providers.ServerApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xhdpi", application = android.app.Application::class)
class FormInOneSheetTest {
    @get:Rule val rule = createComposeRule()

    private val store = object : AddEditProviderModel.Store {
        override var providers: List<Provider> = emptyList()
        override var currentProviderID: String? = null
        override fun credential(provider: Provider) = ""
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) {}
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) {}
    }
    private val none = EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE)
    private val wire = EndpointProbe.Catalog(detectKind = { LocalServerKind.UNKNOWN }, listOllama = { none }, listLMStudio = { none }, liveCatalog = { _, _, _, _ -> none },
        loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() }, validateKey = { _, _ -> ProviderKeyValidator.ValidationResult.SUCCESS },
        askServer = { _, _, known, _ -> delay(ANSWERS_MS); ServerApi.Answer(known ?: WireFormat.ANTHROPIC_MESSAGES, null, EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("m1", "m1", "", "")))) },
        checkWireKey = { _, _ -> 400 to ByteArray(0) })

    private var route by mutableStateOf<Route>(Route.Where)
    private var opener: Route = Route.Where
    private lateinit var model: AddEditProviderModel

    private fun show(settled: Boolean = true) {
        val parentOf: (Route) -> Route? = { r -> if (FormOpener.isForm(r)) FormOpener.parent(opener) else Route.Chat("t") }
        rule.setContent { TeemoonTheme(dark = false) { Box(Modifier.fillMaxSize()) {
            val top = FormOpener.sheetA(route); var shown by remember { mutableStateOf<Route>(opener) }; top?.let { shown = it }
            IosSheet(visible = top != null, tops = sheetTops(top, whereFirstRun = false, fontScale = 1f), onDismiss = { route = Route.Chat("t") }, grabber = false, containerColor = Color.LightGray) {
                SheetPages(top ?: shown, parentOf, seeking = false, progress = 0f) { page ->
                    if (page !is Route.AddPlace) Box(Modifier.fillMaxSize().testTag("where.page"))
                    else {
                        val m = remember(page) { AddEditProviderModel(Mode.Add, startsCustom = true, customStart = CustomStart.CLOUD_KEY).also { it.store = store; it.probeCatalog = wire; model = it } }
                        val gone = route != page || LocalSheetLeaving.current?.now == true
                        SideEffect { if (gone) m.leave() else m.returned() }
                        AddEditProviderScreen(m, onDone = { route = FormOpener.afterAdding(false, opener) ?: Route.Chat("t") }, onCancel = { route = parentOf(page)!! }, focusOnOpen = false, advancedOpen = true)
                    }
                }
            }
        } } }
        if (settled) settle() else rule.mainClock.advanceTimeBy(100)
    }
    private fun settle() = rule.mainClock.advanceTimeBy(1_500)
    private fun tag(t: String) = rule.onAllNodesWithTag(t).fetchSemanticsNodes().size
    /** The sheet's top edge, as a share of the screen. */
    private fun top() = rule.onNodeWithTag("sheet").fetchSemanticsNode().boundsInRoot.top / rule.onRoot().fetchSemanticsNode().size.height

    private fun open() { rule.runOnIdle { route = Route.AddPlace(null, CustomStart.CLOUD_KEY) }; settle() }
    /** Filled in and connected, with "save" tapped and its check still out. */
    private fun saving() {
        rule.runOnIdle { model.endpointEdited("api.example.com/v1"); model.enterKey("server-key"); model.onAnimatedChange {} }
        rule.onNodeWithTag("form.connect").performClick(); settle()
        rule.onNodeWithTag("provider.save").performClick(); rule.mainClock.advanceTimeBy(100)
        assertTrue("precondition: the check is out", model.checkingKeyForSave)
    }

    @Test fun aFormIsPushedIntoTheSheetThatIsUpAndBackLeavesItWhereItWas() {
        show(); assertEquals(SheetDetents.WHERE, top(), 0.01f)
        open()
        assertEquals("one sheet", 1, tag("sheet")); assertEquals(1, tag("sheet.scrim"))
        assertEquals("the page under it is gone, not behind it", 0, tag("where.page"))
        assertEquals("full height, above the keyboard", SheetDetents.LARGE, top(), 0.01f)
        rule.onNodeWithContentDescription("back").performClick(); settle()
        assertEquals(1, tag("where.page")); assertEquals(1, tag("sheet"))
        assertEquals("the sheet is as it was found", SheetDetents.WHERE, top(), 0.01f)
    }

    /** A row tapped while the sheet is still rising: back rests at the where sheet's own height, not wherever it was caught. */
    @Test fun aFormOpenedWhileTheSheetIsStillRisingComesBackToItsRestingHeight() {
        rule.mainClock.autoAdvance = false
        show(settled = false); assertTrue("precondition: still rising", top() > SheetDetents.WHERE + 0.02f)
        open(); assertEquals(SheetDetents.LARGE, top(), 0.01f)
        rule.runOnIdle { route = Route.Where }; settle()
        tag("where.page"); settle()   // a look at the tree lets the stepped clock recompose; the slide runs after it
        assertEquals(1, tag("where.page"))
        assertEquals(SheetDetents.WHERE, top(), 0.01f)
    }

    /**
     * protects: rule C, "adding or editing a place, key or server is a page sliding inside the sheet that is up" at full height, from
     * settings as from the where sheet (the maintainer's rules, 2026-12-22; the independent review of that change). The settings sheet
     * rests where a closed sheet's detents are, so the sheet never learned them: a form pushed from settings › places & keys
     * stayed at half height, its fields under the keyboard.
     */
    @Test fun aFormPushedFromSettingsRaisesItsSheetTooAndBackLeavesItWhereItWas() {
        val cloudKeys = Route.PlacesHub
        opener = cloudKeys; route = Route.Chat("t")
        show(); assertEquals("precondition: no sheet yet", 0, tag("sheet"))
        rule.runOnIdle { route = cloudKeys }; settle()
        assertEquals(SheetDetents.MEDIUM, top(), 0.01f)
        open()
        assertEquals("full height, above the keyboard", SheetDetents.LARGE, top(), 0.01f)
        rule.onNodeWithContentDescription("back").performClick(); settle()
        assertEquals(1, tag("where.page")); assertEquals("the sheet is as it was found", SheetDetents.MEDIUM, top(), 0.01f)
    }

    /** A form the chat opened is the sheet: it comes up to full height from nowhere, and nothing is remembered as raised. */
    @Test fun aFormTheChatOpenedIsTheSheetItselfAtFullHeight() {
        opener = Route.Chat("t"); route = Route.Chat("t")
        show(); assertEquals(0, tag("sheet"))
        open()
        assertEquals(1, tag("sheet")); assertEquals(SheetDetents.LARGE, top(), 0.01f)
    }

    @Test fun backWhileTheCheckIsOutSavesNothing() {
        show(); open(); saving()
        rule.onNodeWithContentDescription("back").performClick(); settle(); settle()
        assertEquals(1, tag("where.page")); assertTrue(store.providers.isEmpty()); assertNull(store.currentProviderID)
    }

    @Test fun swipingTheOneSheetDownWhileTheCheckIsOutSavesNothingAndEndsAtTheChat() {
        show(); open(); saving()
        rule.onNodeWithTag("sheet").performTouchInput { val x = width / 2f; down(Offset(x, 40f)); for (i in 1..20) moveTo(Offset(x, 40f + 70f * i)); advanceEventTime(100); up() }
        settle(); settle()
        assertTrue(store.providers.isEmpty()); assertEquals(Route.Chat("t"), route); assertEquals(0, tag("sheet"))
    }

    @Test fun aSaveFromTheWhereSheetEndsInTheChat() {
        show(); open(); saving(); settle(); settle()
        assertEquals("https://api.example.com/v1/messages", store.providers.single().endpoint); assertEquals(Route.Chat("t"), route)
    }

    /** "advanced" › api: what was found stands beside "automatic", and a pick is the choice. */
    @Test fun theApiRowShowsWhatWasFoundAndTakesAChoice() {
        show(); open()
        rule.onNodeWithTag("form.api").performScrollTo().assertExists(); rule.onNode(hasText("automatic")).assertExists()
        rule.runOnIdle { model.endpointEdited("api.example.com/v1"); model.onAnimatedChange {} }
        rule.onNodeWithTag("form.connect").performClick(); settle()
        rule.onNode(hasText("automatic · messages")).assertExists()
        rule.onNodeWithTag("form.api").performScrollTo().performClick(); settle()
        rule.onNodeWithText("chat completions").performClick(); settle()
        assertEquals(WireFormat.OPENAI_CHAT, model.apiChoice); assertEquals("https://api.example.com/v1/chat/completions", model.savedEndpoint)
    }

    /** The drag takes ~0.5 s from the tap, the slide away ~0.3 s: the check answers between the two. */
    private companion object { const val ANSWERS_MS = 640L }
}
