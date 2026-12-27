// android leads; iOS ports from this commit (1.1.2 incident sheet, the maintainer's pick "B + lock tweak", 2026-11-27 in review,
// the planning notes). The sheet as a user meets it: every way out counts as seen, across a restart.
// Robolectric (the motion package: its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.InMemoryPrefs
import ai.teemoon.app.IncidentSheetHost
import ai.teemoon.app.IncidentSheetRule
import ai.teemoon.app.IncidentSheetSeen
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.IncidentNotice
import ai.teemoon.confidential.IncidentSheetCopy
import ai.teemoon.confidential.IncidentWarning
import ai.teemoon.providers.Provider
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class IncidentSheetHostTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val page = "incidents/2026-11-06-nearai-sglang.md"
    private val incident = AuditIndex.Incident("closed", "Between 6 and 8 November 2026, an attacker ran code inside one near.ai server.",
        listOf(AuditIndex.Incident.Scope("provider", "nearai")), AuditIndex.Incident.Window("2026-11-06", "2026-11-08"), null)
    private val nowMs = Instant.parse("2026-11-26T12:00:00Z").toEpochMilli()
    private fun everyday(): IncidentNotice.Notice {
        val base = AuditIndex.Index(schema = 1, images = emptyMap(), manifests = emptyMap(), measured = emptyList(), incidents = AuditIndex.Incidents(mapOf(page to incident)))
        val audit = AuditIndex(fixedIndex = base)
        return IncidentNotice.shown(IncidentWarning.evaluate(audit, Provider.nearAI, null, null, nowMs), nowMs).first { it.everyday }
    }

    private val prefs = InMemoryPrefs()
    private var seen = IncidentSheetSeen(prefs)
    private var revision by mutableIntStateOf(0)
    private var count by mutableIntStateOf(2)
    private var showedExposed = 0
    private var chatOpen by mutableStateOf(true)

    /** The app's wiring: the sheet the rule gives over an open near.ai chat; a close marks it seen (MainActivity). */
    private fun host() = rule.setContent {
        revision.let { _ ->
            TeemoonTheme { Box(Modifier.fillMaxSize().background(Color.Black)) {
                val n = if (chatOpen) IncidentSheetRule.sheet(listOf(everyday()), seen::isSeen) else null
                IncidentSheetHost(n, exposedCount = count, onClosed = { seen.markSeen(it); revision++ }, onShowExposed = { showedExposed++ })
            } }
        }
    }

    /** A restart: a new store over the same prefs, the chat opened again. */
    private fun relaunch() { rule.runOnIdle { seen = IncidentSheetSeen(prefs); chatOpen = false }; rule.waitForIdle(); rule.runOnIdle { chatOpen = true; revision++ }; rule.waitForIdle() }

    private fun assertGoneForGood() {
        rule.waitForIdle()
        rule.onNodeWithTag("incidentSheet").assertDoesNotExist()
        relaunch()
        rule.onNodeWithTag("incidentSheet").assertDoesNotExist()
        assertEquals(true, prefs.getBoolean(IncidentSheetSeen.key(everyday())))
    }

    /**
     * Proof clip, 2026-11-28: a fresh near.ai chat focused its empty composer, and the keyboard rose over the sheet and hid
     * "got it". When the sheet comes up it takes the focus away, so no keyboard sits over it.
     */
    @Test fun theSheetPutsTheKeyboardAway() {
        chatOpen = false
        val field = androidx.compose.ui.focus.FocusRequester()
        rule.setContent {
            revision.let { _ ->
                TeemoonTheme { Box(Modifier.fillMaxSize().background(Color.Black)) {
                    androidx.compose.foundation.text.BasicTextField("", {}, Modifier.focusRequester(field).testTag("composer"))
                    val n = if (chatOpen) IncidentSheetRule.sheet(listOf(everyday()), seen::isSeen) else null
                    IncidentSheetHost(n, exposedCount = count, onClosed = { seen.markSeen(it); revision++ }, onShowExposed = {})
                } }
            }
        }
        rule.runOnIdle { field.requestFocus() }
        rule.onNodeWithTag("composer").assertIsFocused()
        rule.runOnIdle { chatOpen = true }
        rule.waitForIdle()
        rule.onNodeWithTag("incidentSheet").assertIsDisplayed()
        rule.onNodeWithTag("composer").assertIsNotFocused()
    }

    @Test fun gotItClosesItForGood() {
        host()
        rule.onNodeWithTag("incidentSheet").assertIsDisplayed()
        rule.onNodeWithText(IncidentSheetCopy.drawn("near.ai had a security incident, 6–8 nov")).assertIsDisplayed()
        rule.onNodeWithTag("incidentSheet.gotIt").performClick()
        assertGoneForGood()
    }

    @Test fun aSwipeDownClosesItForGood() {
        host()
        rule.onNodeWithTag("incidentSheet").performTouchInput { swipeDown(startY = top + 10f, endY = bottom + 400f, durationMillis = 200) }
        assertGoneForGood()
    }

    /**
     * 2026-12-09, match iOS: the sheet is IosSheet, as every other sheet (iOS draws a system half sheet,
     * TrustUi112Views.swift:170, `.presentationDetents([.medium])`): floating, its corners concentric with the screen.
     */
    @Test fun theSheetIsHostedByIosSheet() {
        host()
        rule.onNode(androidx.compose.ui.test.hasTestTag("incidentSheet") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("sheet"))).assertIsDisplayed()
        rule.onNodeWithTag("sheet.grabber").assertIsDisplayed()
    }

    @Test fun aScrimTapClosesItForGood() {
        host()
        rule.onNodeWithTag("sheet.scrim").performTouchInput { click(androidx.compose.ui.geometry.Offset(centerX, top + 40f)) }
        assertGoneForGood()
    }

    @Test fun backClosesItForGood() {
        host()
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertGoneForGood()
    }

    @Test fun showChatsClosesItAndOpensTheFilteredList() {
        host()
        rule.onNodeWithTag("incidentSheet.showExposed").performClick()
        rule.runOnIdle { assertEquals(1, showedExposed) }
        assertGoneForGood()
    }

    @Test fun showChatsOnlyWithAMarkedChat() {
        count = 0; host()
        rule.onNodeWithTag("incidentSheet.gotIt").assertIsDisplayed()
        rule.onNodeWithTag("incidentSheet.showExposed").assertDoesNotExist()
        rule.runOnIdle { count = 1 }
        rule.onNodeWithTag("incidentSheet.showExposed").assertIsDisplayed()
    }

    @Test fun anUnseenIncidentStillShowsAfterARestart() {
        host()
        relaunch()
        rule.onNodeWithTag("incidentSheet").assertIsDisplayed()
        assertNull(prefs.getBoolean(IncidentSheetSeen.key(everyday())))
    }
}
