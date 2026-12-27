// ports: teemoonTests/PlayBuildConfigTests.swift @ iOS port pending (1.3)
//  (the maintainer 2026-12-15): "a new build ... separate from my dev build thats empty and lets me play w onboarding". iOS makes
// teemoon play a build configuration that alone defines PLAY; Android makes it a Gradle property (`-Pteemoon.playId=true`) that
// alone adds src/playOnly and src/playOn (docs/ANDROID_NATIVE.md). These hold the store build free of start over: main reaches
// it only through PlayBuild, whose store half (src/playOff) is a no-op, and the build script adds the play sources, the play id
// and the play label only behind the property. tools/check_play_build.py checks a packaged APK for the same.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlayBuildGuardTest {
    companion object {
        const val PLAY_ID = "ai.teemoon.app.play"
        /** The start-over code's names: every type in src/playOnly. */
        private val NAMED = Regex("""\bStartOver\w*\b""")

        /** Lines naming start-over code, comments aside. */
        fun leaks(source: String): List<String> = source.lines().map { it.trim() }
            .filter { !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") }
            .map { it.substringBefore(" // ") }
            .filter { NAMED.containsMatchIn(it) }

        /** PlayBuild's public members (the object's own indent, annotations allowed): what both halves must declare alike. */
        fun api(source: String): Set<String> =
            Regex("""(?m)^ {4}(?:@\w+(?:\([^)]*\))?\s+)*(?:const\s+)?(?:fun|val)\s+(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()

        /** The body of the first `if (<cond>) {` block in [script] whose line contains [opener], braces matched. */
        fun block(script: String, opener: String): String {
            val start = script.indexOf(opener)
            require(start >= 0) { "no '$opener' in the build script" }
            val open = script.indexOf('{', start)
            var depth = 0
            for (i in open until script.length) {
                when (script[i]) { '{' -> depth++; '}' -> if (--depth == 0) return script.substring(open + 1, i) }
            }
            error("unbalanced block after '$opener'")
        }
    }

    @Test fun theScannerCatchesALeak() {
        assertEquals(1, leaks("StartOverScreen(model)").size)
        assertEquals(1, leaks("val so = StartOver(marker, roots)").size)
        assertEquals(1, leaks("StartOverCopy.FOOTER").size)
        assertTrue("the seam's own names are not the code's", leaks("PlayBuild.SettingsPage(onBack = {})").isEmpty())
        assertTrue(leaks("// StartOver lives in src/playOnly").isEmpty())
        assertTrue(leaks("PlayBuild.beforeStores(this)").isEmpty())
        assertTrue(leaks("PlayBuild.offersStartOver").isEmpty())
    }

    /** Main, and the store's no-op half, name no start-over type: the store build compiles neither play directory. */
    @Test fun mainReachesStartOverOnlyThroughTheSeam() {
        val dirs = listOf(File("src/main/kotlin"), File("src/playOff/kotlin"))
        dirs.forEach { assertTrue("$it is missing", it.isDirectory) }
        var seamCalls = 0
        for (f in dirs.flatMap { d -> d.walk().filter { it.isFile && it.extension == "kt" }.toList() }) {
            val code = f.readText()
            val bad = leaks(code)
            assertTrue("$f names start-over code outside PlayBuild: $bad", bad.isEmpty())
            seamCalls += Regex("""\bPlayBuild\.\w+""").findAll(code).count()
        }
        assertTrue("the launch hook, the settings section and the page go through PlayBuild ($seamCalls)", seamCalls >= 3)
    }

    @Test fun bothHalvesOfTheSeamDeclareTheSameApi() {
        val on = File("src/playOn/kotlin/ai/teemoon/app/PlayBuild.kt").readText()
        val off = File("src/playOff/kotlin/ai/teemoon/app/PlayBuild.kt").readText()
        assertEquals(api(on), api(off))
        assertTrue(api(on).containsAll(setOf("isPlay", "offersStartOver", "beforeStores", "SettingsSection", "SettingsPage")))
        assertTrue("the store half names nothing of start over", leaks(off).isEmpty())
        assertTrue("the store half says it is not play", off.contains("isPlay: Boolean = false") || off.contains("isPlay = false"))
    }

    /** The store half answers false, and the id this test run was built with agrees with it. */
    @Test fun thisBuildIsPlayOnlyUnderThePlayId() {
        assertEquals(BuildConfig.APPLICATION_ID == PLAY_ID, PlayBuild.isPlay)
        assertEquals(PlayBuild.isPlay, PlayBuild.offersStartOver)
        if (!PlayBuild.isPlay) assertFalse(BuildConfig.APPLICATION_ID.contains("play"))
    }

    /** The build script: the property, and every play-only line behind it. */
    @Test fun theBuildScriptAddsPlayOnlyBehindTheProperty() {
        val script = File("build.gradle.kts").readText()
        assertTrue(script.contains("""val playId = project.findProperty("teemoon.playId") == "true""""))
        // the store's id and label are the defaults; the play ones are set only in the variant's play block
        assertTrue(script.contains("""applicationId = "ai.teemoon""""))
        assertTrue(script.contains("""manifestPlaceholders["appLabel"] = "teemoon""""))
        assertTrue(script.contains("""val play = playId && variant.buildType in playBuildTypes"""))
        val playBlock = block(script, "if (play) {")
        for (needle in listOf("src/playOnly/kotlin", "src/playOnly/res", "applicationId.set(\"$PLAY_ID\")", "\"teemoon play\"")) {
            assertTrue("the play block sets $needle", playBlock.contains(needle))
            assertEquals("$needle appears outside the play block", 1, Regex(Regex.escape(needle)).findAll(script).count() -
                testSourceUses(script, needle))
        }
        assertTrue(script.contains("""addStaticSourceDirectory(if (play) "src/playOn/kotlin" else "src/playOff/kotlin")"""))
        // the JVM suite compiles src/playOnly when the build is not play (in a play build main already has it)
        assertTrue(script.contains("""if (!playId) android.sourceSets.getByName("test").kotlin.directories.add("src/playOnly/kotlin")"""))
        // play excludes the dev and e2e ids: one app per property
        assertTrue(script.contains("teemoon.playId cannot be combined"))
    }

    private fun testSourceUses(script: String, needle: String) =
        if (needle == "src/playOnly/kotlin") script.lines().count { it.contains("sourceSets.getByName(\"test\")") && it.contains(needle) } else 0
}
