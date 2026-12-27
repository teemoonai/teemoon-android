// android-first: iOS port pending (1.2.2)
//
// protects: "a key 'autodetect keys' finds for a server the user already set up by hand replaces the key only: the setup's name,
// model and header stay the user's" (the 1.2.2 review, 2026-12-22). ProviderHealing.rekeyed had its own test; the store that calls it,
// AppState.addKeysStore, had none, and it is the only place the rule is wired. Robolectric (the motion package: its own JVM, never
// beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.AppState
import ai.teemoon.app.FoundKeys
import ai.teemoon.providers.EndpointModelCatalog.FailureKind
import ai.teemoon.providers.EndpointModelCatalog.ProbeResult
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.KeyPaste
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.ProviderKeyValidator
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import ai.teemoon.providers.KeyServer
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.Provider
import ai.teemoon.providers.SecretCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class AutodetectKeepsMySetupTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /** The JVM has no AndroidKeyStore: the keys sit in the test's files dir as they are. */
    internal object PlainCipher : SecretCipher {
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

    private fun found(name: String) = KeyServer.named(name)!!.let { it.destination(it.addresses[0]).provider().equipping("first-model") }

    @Test fun aFoundKeyForAServerAlreadySetUpReplacesTheKeyOnly() {
        val app = AppState(context, keyCipher = PlainCipher)
        val mine = Provider(id = "work", name = "work", endpoint = "https://api.mistral.ai/v1/chat/completions", model = "m1", equippedModels = listOf("m1", "m2"), authHeaderName = "x-api-key", requiresAPIKey = true)
        val id = app.providerStore.addProvider(mine); app.providerStore.setCredential("old-key", id)

        app.addKeysStore.connect(found("MISTRAL_API_KEY"), "new-key")
        val kept = app.providers.value.single()
        assertEquals("the setup is the user's own, as it was", listOf(id, "work", "m1", "x-api-key", listOf("m1", "m2")), listOf(kept.id, kept.name, kept.model, kept.authHeaderName, kept.equipped))
        assertEquals("new-key", app.credentialFor(kept)); assertEquals("new-key", app.addKeysStore.credential(mine.endpoint))

        // a provider with no setup yet is added beside it, with the model its key's list named
        app.addKeysStore.connect(found("DEEPSEEK_API_KEY"), "deep-key")
        val added = app.providers.value.single { it.id != id }
        assertEquals(listOf("deepseek", "https://api.deepseek.com/chat/completions", "first-model"), listOf(added.name, added.endpoint, added.model))
        assertEquals("deep-key", app.credentialFor(added)); assertEquals("the first key stays where it was", "new-key", app.credentialFor(kept))
    }

    /** protects: the key is stored first: when the keystore refuses, no setup without a key is left, one that was there is as it was, and the next try works (2026-12-27). */
    @Test fun aRefusedKeyLeavesNoSetupBehind() = kotlinx.coroutines.runBlocking {
        var refuses = false
        val app = AppState(context, keyCipher = object : SecretCipher { override fun encrypt(plain: ByteArray) = if (refuses) throw java.security.ProviderException("Keystore operation failed") else plain; override fun decrypt(blob: ByteArray) = blob })
        val id = app.providerStore.addProvider(Provider.fireworks.copy(id = "mine", name = "work")); app.providerStore.setCredential("fw_old", id); val before = app.providers.value
        refuses = true
        for (p in listOf(found("MISTRAL_API_KEY"), Provider.fireworks)) assertTrue(runCatching { app.addKeysStore.connect(p, "TESTtest01abcdef0123456789") }.isFailure)
        assertEquals(before, app.providers.value); assertEquals("fw_old", app.credentialFor(before.single()))
        refuses = false; app.addKeysStore.connect(found("MISTRAL_API_KEY"), "TESTtest01abcdef0123456789"); assertEquals(2, app.providers.value.size)
    }

    /** protects: the pick made at the first send lands on the setup as it is stored then, and no empty id is ever written (2026-12-26). */
    @Test fun aPickForASetupWithNoModelKeepsWhatChangedMeanwhile() {
        val app = AppState(context, keyCipher = PlainCipher); val bare = KeyServer.named("MISTRAL_API_KEY")!!.let { it.destination(it.addresses[0]).provider() }
        app.addKeysStore.connect(bare, "a-key"); val opened = app.providers.value.single(); assertEquals("" to emptyList<String>(), opened.model to opened.equipped)
        app.providerStore.updateProvider(opened.copy(name = "renamed"))   // while its list was open
        app.applyBrowseSelection(opened, KnownModel(" ", "", "", "")); assertEquals("", app.providers.value.single().model)
        app.applyBrowseSelection(opened, KnownModel("picked", "Picked", "", ""))
        assertEquals(listOf("renamed", "picked", listOf("picked")), app.providers.value.single().let { listOf(it.name, it.model, it.equipped) })
        assertEquals(opened.id, app.selected?.id); assertEquals("a-key", app.credentialFor(app.providers.value.single()))
        app.remove(opened.id); app.applyBrowseSelection(opened, KnownModel("late", "Late", "", "")); assertTrue("a deleted setup does not come back", app.providers.value.isEmpty())
    }

    /** protects: keys added on the way to a chat are what that chat runs on: the first new setup WITH a model, also with another place in use; from settings nothing moves (2026-12-26). */
    @Test fun theChatRunsOnTheFirstAddedSetupWithAModel() = kotlinx.coroutines.runBlocking {
        val app = AppState(context, keyCipher = PlainCipher); val old = app.providerStore.addProvider(Provider.fireworks.copy(id = "old")); app.select(old)
        val offline = ProbeResult.Failed(FailureKind.OFFLINE)
        val catalog = EndpointProbe.Catalog(detectKind = { LocalServerKind.UNKNOWN }, listOllama = { offline }, listLMStudio = { offline }, liveCatalog = { _, _, _, _ -> offline }, loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() },
            validateKey = { _, _ -> ProviderKeyValidator.ValidationResult.SUCCESS }, checkModels = { _, _, _ -> offline }, checkAttestation = { _, _ -> 500 },
            checkWireKey = { _, _ -> 400 to ByteArray(0) }, askServer = { _, _, api, header -> ai.teemoon.providers.ServerApi.Answer(api, header, offline) })
        suspend fun paste(text: String) = FoundKeys(app, catalog).also { it.model.apply(KeyPaste.parse(text)); it.model.checkAll(); it.model.checkAndSave() }
        val keys = paste("OPENAI_API_KEY=TESTtest01abcdef0123456789aa\nXAI_API_KEY=xai-TESTxTESTxTESTxTEST0123456789\n")
        assertEquals("a page of settings moves nothing", old, app.selected?.id); assertEquals(3, app.providers.value.size)
        keys.use(); assertEquals("https://api.x.ai/v1/chat/completions", app.selected?.endpoint); assertTrue(app.selected?.model.orEmpty().isNotBlank())
        app.select(old); paste("XAI_API_KEY=xai-TESTxTESTxTESTxTEST9876543210\n").use(); assertEquals("a replaced key adds nothing", old, app.selected?.id)
        paste("MISTRAL_API_KEY=TESTtest01abcdef0123456789bb\n").use(); assertEquals("with no model, when it is all there is", "mistral", app.selected?.name)
    }

    /** protects: a model is called one thing: after the save the chip says what the found page said, the list's own name, not one made from the id (the real-key run, 2026-12-27). */
    @Test fun theChipSaysTheNameTheFoundPageSaid() = kotlinx.coroutines.runBlocking {
        val app = AppState(context, keyCipher = PlainCipher)
        val names = mapOf("api.fireworks.ai" to KnownModel("accounts/fireworks/models/glm-5p3-flash", "GLM 5.3 Flash", "z", ""), "api.anthropic.com" to KnownModel("claude-haiku-5-5", "Claude Haiku 5.5", "a", ""), "api.mistral.ai" to KnownModel("mistral-9p1-large", "Mistral 9.1 Large", "m", ""))
        fun list(base: String?) = names[base?.removePrefix("https://")?.substringBefore('/')]?.let { ProbeResult.Connected(listOf(KnownModel("another", "Another", "", ""), it)) } ?: ProbeResult.Failed(FailureKind.OFFLINE)
        val catalog = EndpointProbe.Catalog(detectKind = { LocalServerKind.UNKNOWN }, listOllama = { list(null) }, listLMStudio = { list(null) }, liveCatalog = { host, _, _, _ -> list(host) }, loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() },
            validateKey = { _, _ -> ProviderKeyValidator.ValidationResult.SUCCESS }, checkModels = { base, _, _ -> list(base) }, checkAttestation = { _, _ -> 500 }, checkMessagesKey = { _, _ -> 200 }, checkKeyStatus = { _, _ -> 200 }, checkWireKey = { _, _ -> 400 to ByteArray(0) },
            askServer = { base, key, api, header -> ai.teemoon.providers.ServerApi.Answer(api ?: Provider.WireFormat.OPENAI_CHAT, header, if (key.isEmpty()) ProbeResult.Failed(FailureKind.UNAUTHORIZED) else list(base)) })
        val keys = FoundKeys(app, catalog); val m = keys.model
        m.apply(KeyPaste.parse("FIREWORKS_API_KEY=fw_TESTtestTESTtest0123456789ab\nANTHROPIC_API_KEY=sk-ant-api03-TESTtestTESTtest0123456789abcdefTESTtest\nMISTRAL_API_KEY=TESTtest01abcdef0123456789aa\n"))
        m.checkAll(); m.readLists(); m.rows.forEach { r -> m.chooseModel(r.id, r.list!!.last()) }
        val said = m.rows.associate { m.startingModel(it)!!.setup.endpoint to m.startingModel(it)!!.name }; assertEquals(listOf("glm 5.3 flash", "claude haiku 5.5", "mistral 9.1 large"), said.values.toList())
        assertEquals(3, m.checkAndSave())
        assertEquals(said, app.providers.value.associate { it.endpoint to ai.teemoon.providers.WhereProviderPresentation.chipLabel(it, app.catalogStore) })
    }
}
