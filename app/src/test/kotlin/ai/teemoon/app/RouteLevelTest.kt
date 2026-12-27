package ai.teemoon.app

// android-only: the settings sheet's push direction. "add cloud key" opened from cloud keys slid in from the LEFT on the
// Pixel (2026-10-04) — the picker sat at a shallower level than the list that pushes it, so the move animated as a pop.

import ai.teemoon.providers.AddEditProviderModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteLevelTest {
    /** Every push inside a sheet, parent → child, as the screens wire them in MainActivity. */
    private val pushes = listOf(
        Route.Settings to Route.PlacesHub,
        Route.Settings to Route.Appearance,
        Route.Settings to Route.ChatsSettings,
        Route.Settings to Route.Search,
        Route.Settings to Route.Credits,
        Route.PlacesHub to Route.CloudKeyPicker, Route.PlacesHub to Route.AddKeys,
        Route.Where to Route.CloudKeyPicker,   // the first-run push
        // the forms, from every page that opens one (one sheet at a time)
        Route.Where to Route.AddPlace(null, AddEditProviderModel.CustomStart.COMPUTER), Route.Where to Route.EditPlace("p"), Route.Trust to Route.AddPlace("near.ai", null),
        Route.PlacesHub to Route.EditPlace("p"), Route.CloudKeyPicker to Route.AddPlace("Grok", null), Route.CloudKeyPicker to Route.AddKeys,
    )

    @Test fun everyPushGoesDeeperSoItSlidesInFromTheRight() {
        pushes.forEach { (from, to) -> assertTrue("$from → $to animates as a pop", routeLevel(to) > routeLevel(from)) }
    }

    /** For these routes: no first-run push, the form opened from where. */
    private val parentOf: (Route) -> Route? = { routeParent(it, firstRunPush = false, formParent = { Route.Where }, chat = { null }) }

    /**
     * "show chats" after an import swaps the sheet from settings › chats to the chat list — another stack, not its parent.
     * It animated as a pop: the list slid in from a third off the left while the import sheet closed (the maintainer's
     * Pixel, 2026-11-07, "slides in from the left, half indented"). A page from another stack appears; pushes and pops
     * inside one stack keep their slide.
     */
    @Test fun aSwapToAnotherStackAppearsWithoutASlide() {
        assertEquals(PageSwap.SWAP, pageSwap(Route.ChatsSettings, Route.Threads, parentOf))
        assertEquals(PageSwap.SWAP, pageSwap(Route.Settings, Route.Threads, parentOf))
        assertEquals(PageSwap.SWAP, pageSwap(Route.Threads, Route.Where, parentOf))
        // the first-run push (where → the provider picker) is where's own: MainActivity's parentOf says so while it runs
        val firstRun: (Route) -> Route? = { routeParent(it, firstRunPush = true, formParent = { Route.Where }, chat = { null }) }
        pushes.forEach { (from, to) -> val stack = if (from == Route.Where || from == Route.CloudKeyPicker && to == Route.AddKeys) firstRun else parentOf
            // a form's parent is the page that opened it
            val p: (Route) -> Route? = { r -> if (FormOpener.isForm(r)) FormOpener.parent(from) else stack(r) }
            assertEquals("$from → $to", PageSwap.PUSH, pageSwap(from, to, p)); assertEquals("$to → $from", PageSwap.POP, pageSwap(to, from, p)) }
    }

    /** protects: deleting the chat that is open leaves the chats list up, as deleting any other does (the maintainer, 2026-12-26). */
    @Test fun deletingTheOpenChatStaysOnTheList() {
        assertEquals(Route.Threads, Route.Threads.afterOpenChatDeleted("new"))
        assertEquals(Route.Chat("new"), Route.Chat("old").afterOpenChatDeleted("new"))   // the sidebar beside a chat
    }
}
