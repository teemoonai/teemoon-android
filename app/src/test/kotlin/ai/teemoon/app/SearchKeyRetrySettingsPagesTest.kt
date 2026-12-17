// android-only (MainActivity's settings pages; iOS presents settings as one sheet and re-asks on its dismissal —
// teemoon/Inference/SearchKeyRetry.swift on iOS fix/121-search-retry-place). 1.2.1 audit F1: the add-place and edit-place
// forms were not among the settings pages, so a key accepted first was re-asked the moment the add-place form opened,
// with the user still in settings — and the form's save makes the new setup current.
package ai.teemoon.app

import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.ModelBrowserQuery
import ai.teemoon.providers.WhereLocality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchKeyRetrySettingsPagesTest {
    /** MainActivity's effect: the retry is asked for whenever the route is not a settings page. */
    private class Walk {
        val retry = SearchKeyRetry()
        var reAsks = 0
        fun go(route: Route?) { if (!SettingsPages.contains(route)) retry.returnedToChat(currentKey = "good") { reAsks++; true } }
    }

    private val places = listOf(Route.PlacesHub, Route.PlacesManage(WhereLocality.CLOUD), Route.CloudKeyPicker,
        Route.AddPlace("OpenRouter", null), Route.AddPlace(null, AddEditProviderModel.CustomStart.COMPUTER), Route.PlacesManage(WhereLocality.HOME), Route.EditPlace("p1"))

    @Test fun thePlaceFormsAndTheirListsAreSettingsPages() {
        for (r in places) assertTrue("$r is not a settings page: the re-ask fires when it opens", SettingsPages.contains(r))
    }

    /**
     * pm 2026-12-16: the edit form's "download" and the model browser are pages over the form, still in settings. They
     * were not settings pages, so a key accepted first was re-asked when one opened.
     */
    private val overTheForm = listOf(Route.Download("p1"), Route.Browse("p1"), Route.Browse("p1", imagesOnly = true),
        Route.Browse("p1", encryptedOnly = true), Route.Browse("p1", showOnly = setOf(ModelBrowserQuery.Filter.VISION)))

    @Test fun thePagesOverAPlaceFormAreSettingsPages() {
        for (r in overTheForm) assertTrue("$r is not a settings page: the re-ask fires when it opens", SettingsPages.contains(r))
    }

    /** settings › search (key accepted) › places › machines › edit › download: nothing is re-asked until settings closes. */
    @Test fun openingDownloadFromEditPlaceReAsksNothingUntilSettingsCloses() {
        val w = Walk()
        w.retry.offerRaised("t1", "q1", "on-device", "gemma", "on-device")
        w.go(Route.Settings); w.go(Route.Search)
        w.retry.keyAccepted("good")
        for (r in listOf(Route.Settings, Route.PlacesHub, Route.PlacesManage(WhereLocality.HOME), Route.EditPlace("p1"))) w.go(r)
        for (r in overTheForm) { w.go(r); assertEquals("re-asked when $r opened, still in settings", 0, w.reAsks); w.go(Route.EditPlace("p1")) }
        assertEquals(0, w.reAsks)
        w.go(null)
        assertEquals("settings closed and the question was not handed to its chat", 1, w.reAsks)
    }

    @Test fun theOtherSettingsPagesStillAre() {
        for (r in listOf(Route.Settings, Route.Appearance, Route.ChatsSettings, Route.SystemPrompt, Route.NearImport, Route.Search, Route.Credits))
            assertTrue("$r", SettingsPages.contains(r))
    }

    /** The rule: every route RouteCodec can restore waits, but the chat and the sheets over it. A page added later waits too. */
    @Test fun everyRouteButTheChatAndItsSheetsWaits() {
        val chat = setOf("threads", "where", "trust", "reasoning")
        for (code in RouteCodec.CRAWL_SAMPLES + listOf("chat:t1", "download:p1", "edit:p1", "systemprompt", "showonly:VISION|p1")) {
            val r = RouteCodec.decode(code) ?: error(code)
            assertEquals(code, code !in chat && r !is Route.Chat, SettingsPages.contains(r))
        }
    }

    @Test fun theChatAndTheSheetsOverItAreNot() {
        for (r in listOf(null, Route.Chat("t1"), Route.Threads, Route.Where, Route.ReasoningLevels, Route.Trust)) assertTrue("$r", !SettingsPages.contains(r))
    }

    /** The key accepted first, then settings › places › add: nothing is re-asked until settings closes, and then once. */
    @Test fun openingThePlaceFormsAfterAKeyWasAcceptedReAsksNothingUntilSettingsCloses() {
        val w = Walk()
        w.retry.offerRaised("t1", "q1", "on-device", "gemma", "on-device")
        w.go(Route.Settings); w.go(Route.Search)
        w.retry.keyAccepted("good")
        w.go(Route.Settings)
        for (r in places) { w.go(r); assertEquals("re-asked when $r opened, still in settings", 0, w.reAsks) }
        w.go(Route.PlacesHub); w.go(Route.Settings)
        assertEquals(0, w.reAsks)
        w.go(null)
        assertEquals("settings closed and the question was not handed to its chat", 1, w.reAsks)
        w.go(null); assertEquals(1, w.reAsks)
    }
}
