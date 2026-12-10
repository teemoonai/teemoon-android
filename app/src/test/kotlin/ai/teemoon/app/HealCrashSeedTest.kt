// The update-in-place gate's launch-heal crash seed (tools/gates/heal_seed.sh; release RELEASES.md 2026-12-04, "1.2.0 GATE
// ADDED"). Shipped 3917–3919 ran AppState's launch heal() before `_mergeNotice` was initialised, so a launch whose heal produced
// a notice threw before persist() and crash-looped; f5bcc20b moved the declaration. The gate pushes the fixture below into the
// SHIPPED 3919's files/providers.json on the AVD (3919 must crash: that proves the seed), then updates in place to the candidate
// (it must open, heal, and keep the healed config across a second launch). This test holds the fixture to that job in the JVM:
// it must stay a config the current code reads, and its launch must produce both notices and persist them once.
//
// The fixture is frozen in the v2 config shape 3919 reads (ConfigStore, ConfigSnapshot and ProviderConfigProjection are
// unchanged since beta/1.1.1-3919.2). Re-record only if that shape changes in a STORE build, and then against the store build's
// decoder: TEEMOON_RECORD_HEAL_SEED=1 ./gradlew :app:testDebugUnitTest --tests ai.teemoon.app.HealCrashSeedTest
package ai.teemoon.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import ai.teemoon.providers.ConfigLoad
import ai.teemoon.providers.ConfigStore
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderAccounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class HealCrashSeedTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val configFile get() = File(context.filesDir, "providers.json")

    @Before fun fresh() {
        context.applicationInfo.nativeLibraryDir = context.cacheDir.path   // AppState reads it at construction; Robolectric leaves it null
        configFile.delete()
        context.getSharedPreferences("teemoon-settings", Context.MODE_PRIVATE).edit().clear().commit()
        if (System.getenv("TEEMOON_RECORD_HEAL_SEED") == "1") record()
    }

    @Test fun theSeedIsOneRetiredFireworksSetupAndTwoSetupsOnOneEndpointWithNoKeys() {
        val text = fixture.readText()
        val load = ConfigStore(File.createTempFile("seed", ".json").apply { writeText(text) }).load()
        assertTrue("the seed reads as a v2 config: $load", load is ConfigLoad.Ok && !load.repaired)
        val providers = (load as ConfigLoad.Ok).snapshot.providers
        assertEquals(listOf(RETIRED), providers.filter { it.endpoint == Provider.fireworks.endpoint }.map { it.model })
        assertEquals(2, providers.count { ProviderAccounts.endpointKey(it.endpoint) == ProviderAccounts.endpointKey(DUP) })
        assertFalse("no key material in the seed", Regex("(?i)\"[^\"]*(key|token|secret)\"\\s*:\\s*\"[^\"]+\"").containsMatchIn(text.replace("\"requiresAPIKey\"", "")))
    }

    @Test fun theSeedHealsOnceWithBothNoticesAndTheHealedConfigSurvivesTheNextLaunch() {
        fixture.copyTo(configFile)
        val first = AppState(context)
        assertEquals(NOTICE, first.mergeNotice.value)
        val healed = configFile.readText()
        val providers = (ConfigStore(configFile).load() as ConfigLoad.Ok).snapshot.providers
        assertEquals(listOf(SUCCESSOR), providers.filter { it.endpoint == Provider.fireworks.endpoint }.map { it.model })
        assertEquals(1, providers.count { ProviderAccounts.endpointKey(it.endpoint) == ProviderAccounts.endpointKey(DUP) })
        assertEquals(NOTICE, context.getSharedPreferences("teemoon-settings", Context.MODE_PRIVATE).getString(PendingNotice.KEY, null))

        // the second launch: nothing left to heal, the config is not rewritten, and the pending notice is the same text, not doubled
        val second = AppState(context)
        assertEquals(NOTICE, second.mergeNotice.value)
        assertEquals(healed, configFile.readText())
    }

    /** Writes the fixture through ConfigStore, as the app saves it. Fixed ids and times, so a re-record is reviewable as a diff. */
    private fun record() {
        val fireworks = Provider.fireworks.copy(model = RETIRED, equippedModels = listOf(RETIRED))
        // A cloud preset saved twice, not a home server: a self-hosted pair also trips mergeDuplicateMachines, which adds a
        // second merge sentence for the same record, and the gate's notice check should name one merge.
        val router = Provider.openRouter.copy(id = "B0000000-0000-0000-0000-00000000E001", equippedModels = listOf(Provider.openRouter.model))
        val routerAgain = Provider.openRouter.copy(id = "B0000000-0000-0000-0000-00000000E002", name = "my openrouter",
            model = "z-ai/glm-5.3", equippedModels = listOf("z-ai/glm-5.3"))
        val out = File.createTempFile("seed", ".json")
        ConfigStore(out, nowMs = { 1_764_806_400_000 }).save(listOf(fireworks, router, routerAgain), fireworks.id)
        fixture.parentFile!!.mkdirs(); out.copyTo(fixture, overwrite = true)
    }

    companion object {
        /** Gradle runs a module's unit tests in the module's directory. */
        val fixture = File("../tools/gates/fixtures/heal-crash-seed/providers.json")
        const val RETIRED = "accounts/fireworks/models/kimi-k2p6"
        const val SUCCESSOR = "accounts/fireworks/models/kimi-k3"
        /** The endpoint saved twice. No key is seeded and no host is dialled: the gate runs with the AVD in airplane mode. */
        val DUP = Provider.openRouter.endpoint
        /** The notice the candidate must persist; the gate reads the same file. */
        val NOTICE = File("../tools/gates/fixtures/heal-crash-seed/notice.txt").readText().trimEnd('\n')
    }
}
