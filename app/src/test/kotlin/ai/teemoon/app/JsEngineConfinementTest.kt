// protects (security review of the engine plan, 2026-12-20): Jetpack JavaScriptEngine is the verifier's engine and nothing
// else's. The app has one JavaScriptSandbox process; anything else evaluated in it would share the process that computes the trust
// verdict, and a heap-limit hit by anyone kills it for everyone. Future skills run in WebView renderers, never here. The rule, in
// SECURITY.md: no class outside the verifier engine package (`ai.teemoon.nearai.verifier.android`) references
// `androidx.javascriptengine`, and no module but :nearai-verifier-android (and the vendored SDK adapter it builds) declares it, by name
// or through a version-catalog alias. And the SDK's own way in (round 3 of the review): the engine's seam (SandboxConnector,
// PendingSandbox, Sandbox, SandboxIsolate), its test hooks (EngineHooks, callUnpinned, withHooks; round 4) and the adapter's
// AndroidSandboxConnector are named by no class outside `ai.teemoon.nearai.verifier`, and only AppState names AndroidVerifierEngine. Kotlin's `internal` already stops Kotlin callers; this scan stops Java ones too.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File

class JsEngineConfinementTest {
    // assembled, so this file's own class does not carry the needle and the scan does not have to skip itself
    private val needleSlash = listOf("androidx", "javascriptengine").joinToString("/")
    private val needleDot = listOf("androidx", "javascriptengine").joinToString(".")

    private val allowedPackage = "ai/teemoon/nearai/verifier/android/"

    private val repo = File("..").canonicalFile

    /**
     * Every main class this repository compiled, read from each module's own outputs (the app's unit tests run after every module
     * it depends on has compiled): AGP's built-in Kotlin and javac outputs for the debug and release variants, and a JVM module's
     * `classes/{kotlin,java}/main`. Test, test-fixture and instrumented outputs are left out: the rule is about what ships.
     */
    private fun classDirs(): List<File> = repo.listFiles().orEmpty().filter { File(it, "build.gradle.kts").isFile && it.name != "vendor" }.flatMap { module ->
        val build = File(module, "build")
        // benchmark: the release configuration the device frame tests and the macrobenchmarks install
        val variants = listOf("debug", "release", "benchmark")
        variants.flatMap { v ->
            listOf(File(build, "intermediates/built_in_kotlinc/$v").listFiles().orEmpty().map { File(it, "classes") },
                File(build, "intermediates/javac/$v").listFiles().orEmpty().map { File(it, "classes") },
                listOf(File(build, "tmp/kotlin-classes/$v"))).flatten()
        } + listOf(File(build, "classes/kotlin/main"), File(build, "classes/java/main"))
    }.filter { it.isDirectory }

    private fun projectClasses(): Sequence<Pair<String, ByteArray>> = classDirs().asSequence().flatMap { dir ->
        dir.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.map { it.relativeTo(dir).invariantSeparatorsPath to it.readBytes() }
    }

    /** The class file's constant-pool strings (CONSTANT_Utf8): every class, member type and string literal it names. */
    private fun utf8Constants(bytes: ByteArray): List<String> {
        val input = DataInputStream(bytes.inputStream())
        require(input.readInt() == 0xCAFEBABE.toInt()) { "not a class file" }
        input.readUnsignedShort(); input.readUnsignedShort()
        val count = input.readUnsignedShort()
        val strings = ArrayList<String>()
        var i = 1
        while (i < count) {
            when (val tag = input.readUnsignedByte()) {
                1 -> strings += input.readUTF()
                3, 4 -> input.skipBytes(4)
                5, 6 -> { input.skipBytes(8); i++ }   // long and double take two slots
                7, 8, 16, 19, 20 -> input.skipBytes(2)
                9, 10, 11, 12, 17, 18 -> input.skipBytes(4)
                15 -> input.skipBytes(3)
                else -> error("constant-pool tag $tag")
            }
            i++
        }
        return strings
    }

    @Test fun noClassOutsideTheVerifierEnginePackageReferencesJavaScriptEngine() {
        var scanned = 0
        val seen = HashSet<String>()
        val allowedHits = mutableSetOf<String>()
        val offenders = mutableListOf<String>()
        for ((name, bytes) in projectClasses()) {
            scanned++
            seen += name
            // the library's own classes (its R, generated into the app's build), not a reference to it
            if (name.startsWith("$needleSlash/")) continue
            val hits = utf8Constants(bytes).filter { needleSlash in it || needleDot in it }
            if (hits.isEmpty()) continue
            if (name.startsWith(allowedPackage) && name.removePrefix(allowedPackage).none { it == '/' }) allowedHits += name
            else offenders += "$name -> ${hits.first()}"
        }
        assertEquals("only ${allowedPackage.replace('/', '.')} may reference ${needleDot}", emptyList<String>(), offenders)
        // a scan that read nothing would pass: it must have seen the app and the adapter that is allowed to use the engine
        assertTrue("scanned $scanned classes", scanned > 1000)
        assertTrue("the app's own classes were scanned", seen.contains("ai/teemoon/app/AppState.class"))
        assertTrue("the adapter was scanned and found: $allowedHits", allowedHits.any { it.endsWith("AndroidSandboxConnector.class") || it.contains("AndroidSandbox") })
    }

    // The seam's classes, the engine's test hooks and the adapter's connector, as a class file names them (a class reference, a
    // descriptor, a nested class); and the engine's test-only entries, as a member reference names them (Kotlin mangles an internal
    // member's name: callUnpinned$<module>). Round 4 (N2) added PendingSandbox, EngineHooks, callUnpinned and withHooks.
    private val seamName = Regex(
        """ai/teemoon/nearai/verifier/(SandboxConnector|PendingSandbox|Sandbox|SandboxIsolate|EngineHooks|android/AndroidSandboxConnector)([;$]|$)""" +
            """|^(callUnpinned|withHooks)(\$|$)""")
    private val engineEntry = Regex("""ai/teemoon/nearai/verifier/android/AndroidVerifierEngine([;$]|$)""")

    /** The seam names a constant-pool string holds, as the patterns above capture them (a class's or a member's name). */
    private fun seamHits(constant: String): Set<String> =
        seamName.findAll(constant).mapNotNull { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }.toSet()

    /**
     * What the scan must find inside the engine package, so that it is known to catch each outside: the seam's classes, the
     * engine's test hooks and its test-only entries (security review of, round 4, N2).
     */
    private val seamNeedles = setOf("SandboxConnector", "PendingSandbox", "Sandbox", "SandboxIsolate", "EngineHooks", "callUnpinned", "withHooks")

    @Test fun onlyTheEnginePackageNamesTheSeamAndOnlyAppStateMakesTheEngine() {
        val seamOffenders = mutableListOf<String>()
        val entryUsers = mutableSetOf<String>()
        var seamSeenInside = false
        val needlesSeenInside = mutableSetOf<String>()
        for ((name, bytes) in projectClasses()) {
            val strings = utf8Constants(bytes)
            val inside = name.startsWith("ai/teemoon/nearai/verifier/")
            strings.firstOrNull { seamHits(it).isNotEmpty() }?.let { hit -> if (inside) seamSeenInside = true else seamOffenders += "$name -> $hit" }
            if (inside) strings.forEach { needlesSeenInside += seamHits(it) }
            if (!inside && strings.any { engineEntry.containsMatchIn(it) }) entryUsers += name
        }
        assertEquals("only ai.teemoon.nearai.verifier may name the engine's seam or AndroidSandboxConnector", emptyList<String>(), seamOffenders)
        // a scan that never saw the seam would pass: the engine and the adapter name it
        assertTrue("the seam was found inside the engine package", seamSeenInside)
        assertEquals("what the scan catches inside the engine package", seamNeedles, needlesSeenInside - "android/AndroidSandboxConnector")
        // AppState and the classes Kotlin compiles out of it (its lambdas, AppState$...)
        val outsideAppState = entryUsers.filter { it != "ai/teemoon/app/AppState.class" && !it.startsWith("ai/teemoon/app/AppState$") }
        assertEquals("only AppState may make the verifier engine", emptyList<String>(), outsideAppState)
        assertTrue("AppState makes the engine: $entryUsers", entryUsers.isNotEmpty())
    }

    /**
     * The accessors a build script can declare androidx.javascriptengine through without spelling it: each catalog library alias
     * whose module is that group (`libs.<alias, - and _ as .>`), and each bundle that holds one (`libs.bundles.<name>`). A rename of
     * the alias must not hide a declaration from the scan below.
     */
    internal fun catalogAccessors(toml: String): Set<String> {
        var section = ""
        val libraries = mutableSetOf<String>()
        val bundles = mutableMapOf<String, List<String>>()
        for (raw in toml.lines()) {
            val line = raw.substringBefore('#').trim()
            if (line.startsWith("[")) { section = line.trim('[', ']').trim(); continue }
            val key = line.substringBefore('=', "").trim().trim('"')
            if (key.isEmpty()) continue
            val value = line.substringAfter('=')
            when (section) {
                "libraries" -> if (Regex("""androidx\.javascriptengine""").containsMatchIn(value)) libraries += key
                "bundles" -> bundles[key] = Regex(""""([^"]+)"""").findAll(value).map { it.groupValues[1] }.toList()
            }
        }
        fun accessor(alias: String) = alias.replace('-', '.').replace('_', '.')
        return libraries.map { "libs.${accessor(it)}" }.toSet() +
            bundles.filterValues { members -> members.any { it in libraries } }.keys.map { "libs.bundles.${accessor(it)}" }
    }

    @Test fun theCatalogResolverFindsARenamedAliasAndItsBundle() {
        val toml = "[versions]\njs = \"1.0.0\"\n[libraries]\nsandbox-v8 = { module = \"androidx.javascriptengine:javascriptengine\", version.ref = \"js\" }\n" +
            "other = { group = \"androidx.core\", name = \"core\" }\nsplit_form = { group = \"androidx.javascriptengine\", name = \"javascriptengine\" }\n" +
            "[bundles]\nengines = [\"other\", \"sandbox-v8\"]\nplain = [\"other\"]\n"
        assertEquals(setOf("libs.sandbox.v8", "libs.split.form", "libs.bundles.engines"), catalogAccessors(toml))
    }

    @Test fun onlyTheVerifierAdapterDeclaresTheDependency() {
        val allowed = setOf("nearai-verifier-android/build.gradle.kts", "vendor/nearai-inference-sdk-mobile/kotlin/android/build.gradle.kts", "gradle/libs.versions.toml")
        val accessors = catalogAccessors(File(repo, "gradle/libs.versions.toml").readText())
        // the catalog's real alias is found (a resolver that found nothing would make the accessor half of the scan pass vacuously)
        assertTrue("the catalog declares androidx.javascriptengine: $accessors", accessors.isNotEmpty())
        val declaring = repo.walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" && it.name != ".git" && it.name != "node_modules" }
            .filter { it.isFile && (it.name.endsWith(".gradle.kts") || it.name.endsWith(".gradle") || it.name.endsWith(".toml")) }
            .filter { file -> file.readText().let { text -> text.contains("javascriptengine") || accessors.any { Regex("""\b${Regex.escape(it)}\b(?![.\w])""").containsMatchIn(text) } } }
            .map { it.relativeTo(repo).invariantSeparatorsPath }.toSet()
        assertEquals(allowed, declaring)
    }
}
