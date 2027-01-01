// android-first: iOS port pending (1.2.2)
//
// The second security review of the add and key forms (2026-12-22), item 3. A key is stored under its server's address. The edit
// form saved the address, then the key: an edit that moved a setup to another address wrote the key under the new one and left
// the copy under the old one, where nothing listed it and nothing could remove it. A setup added on the old address later
// came with that key, unasked.
package ai.teemoon.app.motion

import ai.teemoon.app.*
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import ai.teemoon.providers.Provider
import ai.teemoon.providers.SecretCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class MovedSetupKeyTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /** The JVM has no AndroidKeyStore: the keys sit in the test's files dir as they are. */
    private object PlainCipher : SecretCipher {
        override fun encrypt(plain: ByteArray) = plain
        override fun decrypt(blob: ByteArray) = blob
    }

    @Before fun up() {
        Dispatchers.setMain(StandardTestDispatcher())
        context.applicationInfo.nativeLibraryDir = context.cacheDir.path   // AppState reads it at construction; Robolectric leaves it null
        File(context.filesDir, "providers.json").delete()
        File(context.filesDir, "keys").deleteRecursively()
        context.getSharedPreferences("teemoon-settings", Context.MODE_PRIVATE).edit().clear().commit()
    }
    @After fun down() = Dispatchers.resetMain()

    private val old = "http://192.168.1.5:8000/v1/chat/completions"
    private val new = "http://192.168.1.9:8000/v1/chat/completions"
    private fun box(id: String, endpoint: String) = Provider(id = id, name = "box", endpoint = endpoint, model = "m", requiresAPIKey = true)
    private fun AppState.keyOf(id: String) = credentialFor(providers.value.first { it.id == id })

    /** The edit form itself, over the app's store. */
    private fun form(app: AppState, id: String) = ai.teemoon.providers.AddEditProviderModel(ai.teemoon.providers.AddEditProviderModel.Mode.Edit(app.providers.value.first { it.id == id })).also { it.store = app.providerStore; it.loadInitialValues() }
    private fun save(app: AppState, from: Provider, to: Provider, key: String) { val f = form(app, from.id); f.endpointEdited(to.endpoint); f.enterKey(key); org.junit.Assert.assertTrue(f.save()) }

    /**
     * protects: a saved key never vanishes, and never goes where the user didn't send it (2026-12-27). From one of the user's own machines to another it comes along on
     * the save; to a server on the internet the save asks for one, and until it has one nothing changes; a keystore that refuses leaves everything as it was.
     */
    @Test fun aSavedKeyIsMovedOrKeptNeverLost() {
        var refuses = false
        val app = AppState(context, keyCipher = object : SecretCipher { override fun encrypt(plain: ByteArray) = if (refuses) throw java.security.ProviderException("x") else plain; override fun decrypt(blob: ByteArray) = blob })
        val id = app.providerStore.addProvider(box("box", old)); app.providerStore.setCredential("the-box-key", id); val before = app.providers.value
        // a public address: the field is empty and shown, and the save asks
        form(app, id).also { it.endpointEdited("https://llm.example.org/v1"); assertEquals("", it.apiKey); org.junit.Assert.assertTrue(it.showKeyField); org.junit.Assert.assertFalse(it.save()); assertEquals("enter your box api key to save this setup.", it.keyFieldError) }
        assertEquals(before, app.providers.value); assertEquals("the-box-key", app.keyOf(id))
        // the keystore refuses: nothing moved
        refuses = true; form(app, id).also { it.endpointEdited(new); org.junit.Assert.assertFalse(it.save()); org.junit.Assert.assertTrue(it.keySaveError) }
        assertEquals(before, app.providers.value); refuses = false; assertEquals("the-box-key", app.keyOf(id))
        // another machine of the user's: the key comes along, and none is left behind
        form(app, id).also { it.endpointEdited(new); assertEquals("not in the field, and asked nowhere before the save", "", it.apiKey); org.junit.Assert.assertTrue(it.save()) }
        assertEquals(new, app.providers.value.single().endpoint); assertEquals("the-box-key", app.keyOf(id)); assertEquals("", app.credentials.credential(old).orEmpty())
        assertEquals("a setup added there comes with no key", "", app.keyOf(app.providerStore.addProvider(box("again", old))))
        // the user empties the field: that is a removal
        form(app, id).also { it.apiKey = ""; org.junit.Assert.assertTrue(it.save()) }; assertEquals("", app.keyOf(id))
    }

    /** protects: a setup moved to a server that takes no key leaves none behind, where nothing would list it (2026-12-27); between the user's own machines it comes along. */
    @Test fun aSetupMovedWithoutAKeyLeavesNoneBehind() {
        val app = AppState(context, keyCipher = PlainCipher)
        fun kept() = File(context.filesDir, "keys").listFiles().orEmpty().map { it.readText() }.filter { it == "the-box-key" }.size   // as they are on disk, listed or not
        // keyed, home to home: it comes along
        val id = app.providerStore.addProvider(box("box", old)); app.providerStore.setCredential("the-box-key", id)
        form(app, id).also { it.endpointEdited(new); org.junit.Assert.assertTrue(it.save()) }
        assertEquals("home to home", "the-box-key" to 1, app.keyOf(id) to kept())
        // a setup that needs no key, over one stored at its address: home to the internet, the field empty
        app.providerStore.updateProvider(app.providers.value.single().copy(requiresAPIKey = false))
        form(app, id).also { it.endpointEdited("https://llm.example.org/v1/chat/completions"); assertEquals("", it.apiKey); org.junit.Assert.assertTrue(it.save()) }
        assertEquals("nothing left behind", "" to 0, app.keyOf(id) to kept())
    }

    @Test fun aSetupMovedToAnotherAddressLeavesNoKeyUnderTheOldOne() {
        val app = AppState(context, keyCipher = PlainCipher)
        val id = app.providerStore.addProvider(box("box", old)); app.providerStore.setCredential("the-box-key", id)
        save(app, box(id, old), box(id, new), "the-box-key")
        assertEquals("the key moved with its setup", "the-box-key", app.keyOf(id))
        val again = app.providerStore.addProvider(box("again", old))
        assertEquals("a copy stayed stored for the old address", "", app.keyOf(again))
    }

    /** Two setups on one address share its key: moving one leaves the other's where it is. */
    @Test fun aKeyAnotherSetupStillUsesStays() {
        val app = AppState(context, keyCipher = PlainCipher)
        val id = app.providerStore.addProvider(box("box", old)); app.providerStore.setCredential("the-box-key", id)
        // a second record on the same address, as a config written before one-record-per-address could hold
        app.uiTestReloadConfig { f -> ai.teemoon.providers.ConfigStore(f).save(listOf(box(id, old), box("twin", old)), id) }
        save(app, box(id, old), box(id, new), "the-box-key")
        if (app.providers.value.any { it.id == "twin" }) assertEquals("the-box-key", app.keyOf("twin"))
    }

    /** An edit that keeps the address (a label, a model) touches no key. */
    @Test fun anEditThatKeepsTheAddressKeepsTheKey() {
        val app = AppState(context, keyCipher = PlainCipher)
        val id = app.providerStore.addProvider(box("box", old)); app.providerStore.setCredential("the-box-key", id)
        app.providerStore.updateProvider(box(id, old).copy(name = "attic", model = "m2"))
        assertEquals("the-box-key", app.keyOf(id))
    }
}
