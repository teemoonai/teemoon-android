package ai.teemoon.app

// ONE SHEET AT A TIME (the maintainer's call, 2026-12-22): adding or editing a place, a key or a server is a page of the sheet that is
// already up. Back returns to the page it was opened from; a save returns there too, or to the list or chat that shows the new place.
// The rule began with the maintainer on the Pixel, 2026-11-06: settings › cloud keys › edit, then cancel, showed the Where sheet at half
// height, because the form's parent was Where for every opener but Trust.

import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.WhereLocality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormOpenerTest {
    private val places = Route.PlacesHub
    private val chat = Route.Chat("t")
    private val forms = listOf(Route.AddPlace("near.ai", null), Route.AddPlace(null, AddEditProviderModel.CustomStart.CLOUD_KEY), Route.EditPlace("p"))

    /** Every way to a form (MainActivity.openForm's callers): the one sheet, the page back returns to, and where a new setup's save ends. */
    @Test fun everyWayToAFormIsAPageOfOneSheet() {
        data class Way(val name: String, val opener: Route?, val firstRun: Boolean, val back: Route, val saved: Route?)
        for (way in listOf(
            Way("first run › connect a computer", Route.Where, true, Route.Where, null),
            Way("first run › use a cloud api › a provider", Route.CloudKeyPicker, true, Route.CloudKeyPicker, null),
            Way("where › get", Route.Where, false, Route.Where, null),
            Way("places & keys › pick a provider instead", Route.CloudKeyPicker, false, Route.CloudKeyPicker, places),
            Way("places & keys", places, false, places, places),
            Way("who can read this? › add a near.ai key", Route.Trust, false, Route.Trust, Route.Trust),
            Way("a chat whose place has no key", chat, false, chat, null),
            Way("a restored form with no opener", null, false, Route.Where, null),
        )) for (form in forms) {
            assertEquals("${way.name}: the form is the sheet's page", form, FormOpener.sheetA(form))
            assertNull("${way.name}: no second sheet", FormOpener.sheetB(form))
            assertEquals("${way.name}: back", way.back, FormOpener.parent(way.opener))
            assertEquals("${way.name}: saved", way.saved, FormOpener.afterAdding(way.firstRun, way.opener))
            assertEquals("${way.name}: full height, above the keyboard", listOf(SheetDetents.LARGE), sheetTops(form, whereFirstRun = false, fontScale = 1f))
        }
    }

    /**
     * The emulator import run (2026-11-06): the import page opened inside the settings sheet at half height, where
     * "choose file…" sat below the fold. v9's design: the import is its own full-height modal sheet (iOS presents it so),
     * over settings › chats.
     */
    @Test fun theImportIsItsOwnFullHeightSheetOverChatsSettings() {
        assertEquals(Route.NearImport, FormOpener.sheetB(Route.NearImport))
        assertEquals(Route.ChatsSettings, FormOpener.sheetA(Route.NearImport))
        assertNull(FormOpener.sheetB(Route.ChatsSettings))
        assertNull(FormOpener.sheetB(Route.Where))
    }

    @Test fun sheetAOutsideTheFormIsUnchanged() {
        assertNull(FormOpener.sheetA(null))
        assertNull(FormOpener.sheetA(chat))
        assertEquals(Route.Where, FormOpener.sheetA(Route.Browse("p")))
        assertEquals(Route.Where, FormOpener.sheetA(Route.Download("p")))
        assertEquals(places, FormOpener.sheetA(places))
    }

    /** The opener is saved state, like the route: a process death mid-edit still goes back to places & keys. */
    @Test fun theOpenerSurvivesASaveAndRestore() {
        assertEquals(places, RouteCodec.decode(RouteCodec.encode(places)))
        for (l in WhereLocality.entries) assertEquals("the two lists behind it, saved before an update", places, RouteCodec.decode("manage:${l.name}"))
        assertEquals(Route.Trust, RouteCodec.decode(RouteCodec.encode(Route.Trust)))
        assertEquals(Route.CloudKeyPicker, RouteCodec.decode(RouteCodec.encode(Route.CloudKeyPicker)))
        for (form in forms) assertEquals(form, RouteCodec.decode(RouteCodec.encode(form)))
        assertEquals("a beta's form for a provider no longer listed", Route.AddPlace(null, AddEditProviderModel.CustomStart.CLOUD_KEY), RouteCodec.decode("add:Anthropic|"))
    }
}
