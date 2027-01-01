// protects (android-only, 2026-12-23): every regular expression of the app and of the vendored SDK is one Android's engine takes, and reads
// as the JVM of these tests does. Android's java.util.regex is ICU. `^\$\{…}*}$` (in a reader since replaced) compiled in every JVM and Robolectric test and
// threw PatternSyntaxException on the phone, where it ended the app at its first near.ai check.
package ai.teemoon.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.TypeInsnNode
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile

/**
 * The patterns are read out of the compiled classes, not the sources: a literal with its constants folded in is one constant there. One put
 * together at run time isn't, so [drives] runs the code that makes it, in a copy of the app's classes that notes what each `Regex(…)` is
 * given; a new one fails here until a drive reaches it. ICU itself, the machine's C library, then compiles each (tools/icu_regex.py), and says
 * which characters each of its character classes holds: `\s`, `\d`, `\w` and `\p{…}` are wider in ICU than in Java.
 *
 * Every pattern found is in `src/sharedTest/patterns/app-patterns.txt`, or, for a package only src/devTools has, in
 * `src/devTools/patterns/dev-patterns.txt`; AppPatternsDeviceTest compiles both on a device. TEEMOON_RECORD_PATTERNS=1 writes them.
 *
 * Not seen here: the libraries' own patterns; code only a release build has; an nginx server name that is a pattern itself (near.ai's, matched
 * against a host in ASCII; one that doesn't compile matches nothing); what a pattern means beyond its character classes, of which one
 * difference is known: ICU ends a line at U+000B and U+000C too (`.`, `$`, `(?m)`); and an ICU newer or older than this machine's.
 */
class AppPatternsOnIcuTest {
    private class Found(val site: String, val flags: Int, val pattern: String) {
        val vendored get() = site.startsWith("ai.near.inference.")
        override fun toString() = "$site  ${JsonPrimitive(pattern)}" + if (flags != 0) "  flags $flags" else ""
    }

    // MARK: the compiled classes

    /** Every class the app ships that is teemoon's or the vendored SDK's, by its internal name. */
    private val classes: Map<String, ByteArray> by lazy {
        val out = LinkedHashMap<String, ByteArray>()
        fun take(name: String, bytes: () -> ByteArray) { if ((name.startsWith("ai/teemoon/") || name.startsWith("ai/near/")) && !name.startsWith("ai/teemoon/netguard/") && name.endsWith(".class")) out.putIfAbsent(name.removeSuffix(".class"), bytes()) }
        for (entry in System.getProperty("java.class.path")!!.split(File.pathSeparator).map(::File)) {
            if (listOf("UnitTest", "test-fixtures", "testFixtures").any { it in entry.path }) continue
            if (entry.isDirectory) entry.walk().filter { it.isFile }.forEach { f -> take(f.relativeTo(entry).invariantSeparatorsPath) { f.readBytes() } }
            else if (entry.isFile && entry.name.endsWith(".jar")) JarFile(entry).use { jar -> jar.entries().toList().forEach { e -> take(e.name) { jar.getInputStream(e).use { it.readBytes() } } } }
        }
        out
    }

    private fun MethodInsnNode.makesRegex() = owner == REGEX && name == "<init>" && desc.startsWith("(Ljava/lang/String;")
    /** A regular expression by another door than kotlin.text.Regex: none today, and this test would not see its pattern. */
    private fun MethodInsnNode.otherDoor() = owner == "java/util/regex/Pattern" && name in setOf("compile", "matches") ||
        owner == "java/lang/String" && name in setOf("matches", "split", "replaceAll", "replaceFirst")

    private fun site(c: ClassNode, method: String) = "${c.name.replace('/', '.')}#$method"

    /** Every `Regex(…)` in the classes: its pattern when it is one constant, else null. */
    private fun literals(): List<Pair<String, Found?>> = classes.values.flatMap { bytes ->
        val c = ClassNode().also { ClassReader(bytes).accept(it, ClassReader.SKIP_FRAMES) }
        c.methods.flatMap { m -> m.instructions.toArray().filterIsInstance<MethodInsnNode>().filter { it.makesRegex() }.map { call ->
            val strings = ArrayList<String>(); var flags = 0; var built = false
            var at: AbstractInsnNode = call.previous
            while (!(at is TypeInsnNode && at.opcode == Opcodes.NEW && at.desc == REGEX)) {
                when {
                    at is LdcInsnNode && at.cst is String -> strings += at.cst as String
                    at is FieldInsnNode && at.owner == OPTION -> flags = flags or RegexOption.valueOf(at.name).value
                    at is MethodInsnNode && at.owner == "kotlin/collections/SetsKt" -> Unit
                    at is InsnNode || at.opcode < 0 -> Unit   // dup, the options' array; a label, a line number
                    at is TypeInsnNode && at.desc == OPTION -> Unit
                    else -> built = true
                }
                at = at.previous
            }
            site(c, m.name) to if (built || strings.size != 1) null else Found(site(c, m.name), asCompiled(flags), strings[0])
        } }
    }

    // MARK: patterns made at run time

    /** Called from the copy of the app's classes ([Noting]), once for every `Regex(…)` made there. */
    object Notes {
        val seen: MutableList<Triple<String, Int, String>> = java.util.Collections.synchronizedList(ArrayList())
        @JvmStatic fun saw(pattern: String, site: String) { seen += Triple(site, 0, pattern) }
        @JvmStatic fun saw(pattern: String, option: RegexOption, site: String) { seen += Triple(site, option.value, pattern) }
        @JvmStatic fun saw(pattern: String, options: Set<*>, site: String) { seen += Triple(site, options.sumOf { (it as RegexOption).value }, pattern) }
    }

    /** The app's classes, each telling [Notes] what it hands to `Regex(…)`. Everything else comes from the test's own loader. */
    private inner class Noting : ClassLoader(AppPatternsOnIcuTest::class.java.classLoader) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> = synchronized(this) {
            findLoadedClass(name) ?: classes[name.replace('.', '/')]?.let { b -> noting(b).let { defineClass(name, it, 0, it.size) } } ?: super.loadClass(name, resolve)
        }
        private fun noting(bytes: ByteArray): ByteArray {
            val c = ClassNode().also { ClassReader(bytes).accept(it, 0) }
            for (m in c.methods) for (call in m.instructions.toArray().filterIsInstance<MethodInsnNode>().filter { it.makesRegex() }) {
                val arguments = call.desc.substringAfter('(').substringBefore(')')
                m.instructions.insertBefore(call, InsnNode(if (arguments == "Ljava/lang/String;") Opcodes.DUP else Opcodes.DUP2))
                m.instructions.insertBefore(call, LdcInsnNode(site(c, m.name)))
                m.instructions.insertBefore(call, MethodInsnNode(Opcodes.INVOKESTATIC, Notes::class.java.name.replace('.', '/'), "saw", "(${arguments}Ljava/lang/String;)V", false))
            }
            return ClassWriter(ClassWriter.COMPUTE_MAXS).also(c::accept).toByteArray()
        }
    }

    private fun ClassLoader.instance(name: String): Any = loadClass(name).getField("INSTANCE").get(null)!!
    private fun Any.ask(method: String, vararg arguments: Any): Any? = javaClass.methods.first { it.name == method && it.parameterCount == arguments.size }.invoke(this, *arguments)

    /** Runs what makes a pattern at run time, on words that take it there. */
    private val drives: List<ClassLoader.() -> Unit> = listOf(
        { instance("ai.teemoon.inference.ToolMarkupContainment").ask("sanitize", "an answer") },
        { instance("ai.teemoon.confidential.ChatPath").ask("firstMention", "engine-1", "--url http://engine-1:8000") },
        // what near.ai's recipes hold: an nginx server with a name of each kind
        { instance("ai.teemoon.confidential.NginxText").ask("read",
            "server { server_name ~^GLM-5-2 ~^glm-5-3-flash *.x.ai; location / { set \$up http://engine:8000; proxy_pass \$up; } location /health { return 200; } }", "glm-5-3-flash.near.ai") },
        // each region a provider has: whose host the paste names is looked for
        { for (name in listOf("moonshot", "kimi", "qwen", "minimax", "siliconflow", "z.ai", "zhipu")) instance("ai.teemoon.providers.KeyPaste").ask("redact", "$name china https://api.moonshot.cn/v1\nsk-${"a1B2c3D4".repeat(5)}") },
    )

    private val all: List<Found> by lazy {
        val read = literals()
        val built = read.filter { it.second == null }.map { it.first }.toSet()
        synchronized(Notes.seen) { Notes.seen.clear() }
        val loader = Noting()
        drives.forEach { it(loader) }
        val noted = synchronized(Notes.seen) { Notes.seen.toList() }.filter { it.first in built }
        assertEquals("a pattern put together at run time that no drive of this test reaches: add one to `drives`", emptySet<String>(), built - noted.map { it.first }.toSet())
        (read.mapNotNull { it.second } + noted.map { (site, flags, pattern) -> Found(site, asCompiled(flags), pattern) }).distinctBy { it.toString() }.sortedBy { it.toString() }
    }

    // MARK: ICU

    /** What [tool] says of [asks]; null when this machine has no ICU. */
    private fun icu(asks: JsonArray): JsonObject? {
        val process = ProcessBuilder("python3", "-I", File(root, "tools/icu_regex.py").path).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val answer = java.util.concurrent.CompletableFuture.supplyAsync { process.inputStream.bufferedReader().readText() }
        process.outputStream.bufferedWriter().use { it.write(asks.toString()) }
        check(process.waitFor(60, TimeUnit.SECONDS)) { process.destroyForcibly(); "tools/icu_regex.py did not end" }
        if (process.exitValue() == NO_ICU) {
            check(System.getenv("CI") != "true") { "this machine has no ICU library (Ubuntu: apt-get install libicu-dev): no pattern was checked against Android's engine" }
            return null
        }
        check(process.exitValue() == 0) { "tools/icu_regex.py ended with ${process.exitValue()}" }
        return Json.parseToJsonElement(answer.get(10, TimeUnit.SECONDS)).jsonObject
    }

    private fun ask(found: Found) = JsonObject(mapOf("pattern" to JsonPrimitive(found.pattern), "flags" to JsonPrimitive(found.flags)))

    /** The check itself finds the fault it was written for, and would for the other constructs ICU refuses. */
    @Test fun icuRefusesWhatEndedTheApp() {
        val refused = listOf("^\\$\\{[A-Za-z_][A-Za-z0-9_]*:-[^\${}\"' ]*}$", "a{", "[a[b]", "(?<=a*)b", "(?U)a")
        val answers = icu(JsonArray(refused.map { ask(Found("", 0, it)) }))
        assumeTrue("no ICU on this machine", answers != null)
        assertEquals("the pattern of 2026-12-23, at the place the phone named", "U_REGEX_RULE_SYNTAX near index 40", answers!!.results()[0]["error"]?.jsonPrimitive?.content)
        for ((i, r) in answers.results().withIndex()) assertTrue("ICU takes ${refused[i]}", r["error"] != null)
    }

    /**
     * No pattern comes in by a door this test doesn't watch. [otherDoor] was written and asked nowhere, so a `Pattern.compile(…)` or a
     * `String.matches("…")` would have been made on the phone without ICU ever reading it (the last look of 2026-12-23).
     */
    @Test fun noPatternIsMadeByAnotherDoor() {
        val doors = classes.values.flatMap { bytes ->
            val c = ClassNode().also { ClassReader(bytes).accept(it, ClassReader.SKIP_FRAMES) }
            c.methods.flatMap { m -> m.instructions.toArray().filterIsInstance<MethodInsnNode>().filter { it.otherDoor() }.map { "${site(c, m.name)}: ${it.owner}.${it.name}" } }
        }
        assertEquals("regular expressions made without kotlin.text.Regex: this test doesn't read their patterns", emptyList<String>(), doors.distinct())
    }

    @Test fun androidTakesEveryPattern() {
        assertTrue("the scan found ${all.size} patterns: it no longer reads the app's classes", all.size > 80)
        val answers = icu(JsonArray(all.map(::ask)))
        assumeTrue("no ICU on this machine", answers != null)
        val refused = all.zip(answers!!.results()).mapNotNull { (p, r) -> r["error"]?.jsonPrimitive?.content?.let { "$it: $p" } }
        assertEquals("patterns Android refuses (the app dies where they are made)", emptyList<String>(), refused)
    }

    /** The character classes of [pattern] as written: `[…]`, `\\s`, `\\p{L}`; `\\b` as the `\\w` it asks about. */
    private fun classesOf(pattern: String): List<String> {
        val out = ArrayList<String>(); var i = 0
        while (i < pattern.length) when {
            pattern.startsWith("\\Q", i) -> i = pattern.indexOf("\\E", i).let { if (it < 0) pattern.length else it + 2 }
            pattern[i] == '\\' -> { val c = pattern[i + 1]; val end = if (c in "pP" && pattern.getOrNull(i + 2) == '{') pattern.indexOf('}', i) + 1 else i + 2
                if (c in "dDsSwWhHvVpP") out += pattern.substring(i, end) else if (c in "bB") out += "\\w"
                i = end }
            pattern[i] == '[' -> { var depth = 0; val start = i
                do { when (pattern[i]) { '\\' -> i++; '[' -> depth++; ']' -> depth-- }; i++ } while (depth > 0)
                out += pattern.substring(start, i) }
            else -> i++
        }
        return out.distinct()
    }

    private fun JsonArray.ranges(): BooleanArray = BooleanArray(0x10000).also { on -> forEach { r -> val (a, b) = r.jsonPrimitive.content.split("-").map { it.toInt(16) }; on.fill(true, a, b + 1) } }

    /**
     * Every character class holds the same characters on the phone as in these tests, over the BMP and what both Unicode tables know. `\\d` is
     * every script's digits in ICU, `\\s` every space (U+00A0, U+3000, U+2028…): a pattern that means ASCII says so, one that means any space
     * says `[\\s\\p{Z}\\x85]`.
     */
    @Test fun androidReadsEveryCharacterClassAsTheseTestsDo() {
        val answers = icu(JsonArray(all.map { p -> JsonObject(ask(p) + ("classes" to JsonArray(classesOf(p.pattern).map(::JsonPrimitive)))) }))
        assumeTrue("no ICU on this machine", answers != null)
        val unknown = answers!!.getValue("unassigned").jsonArray.ranges()
        val here = HashMap<Pair<String, Int>, BooleanArray>()
        val differ = all.zip(answers.results()).flatMap { (p, r) ->
            classesOf(p.pattern).zip(r["members"]?.jsonArray.orEmpty()).mapNotNull { (c, there) ->
                val on = here.getOrPut(c to p.flags) { val m = java.util.regex.Pattern.compile(c, p.flags).matcher(""); BooleanArray(0x10000) { !it.toChar().isSurrogate() && m.reset(it.toChar().toString()).matches() } }
                val phone = there.jsonArray.ranges()
                val at = on.indices.firstOrNull { on[it] != phone[it] && !it.toChar().isSurrogate() && !unknown[it] && Character.isDefined(it) } ?: return@mapNotNull null
                p to "$c  U+%04X".format(at)
            }
        }
        // the conformance kit pins this pattern (addressShape), and PastedAddress.of hands it ASCII text alone
        val (asciiOnly, ours) = differ.filterNot { it.first.vendored }.partition { it.first.site == "ai.teemoon.providers.PastedAddress\$Companion#<clinit>" }
        assertTrue("$asciiOnly", asciiOnly.all { it.second.endsWith("U+0130") })
        assertEquals("classes that hold other characters on the phone, each with the first", emptyList<String>(), ours.map { "${it.second}: ${it.first}" })
        // the SDK's files are not changed here. Both read what Android itself or the SDK's own glue wrote, and a digit of another script there can
        // only make a number of the same value: WebView's version, and how many more lines an error has
        assertEquals("the vendored SDK's", listOf("EngineSupport#webViewMajor \\d  U+0660", "VerifierGlue#<clinit> \\d  U+0660"),
            differ.filter { it.first.vendored }.map { it.first.site.substringAfterLast('.') + " " + it.second })
    }

    private fun JsonObject.results() = getValue("results").jsonArray.map { it.jsonObject }

    /** Made in a package that only the dev build's sources have (a tree without them has no such class). */
    private fun devOnly(site: String): Boolean {
        val pkg = site.substringBefore('#').substringBeforeLast('.').replace('.', '/')
        return File(root, "app/src/devTools/kotlin/$pkg").isDirectory && !File(root, "app/src/main/kotlin/$pkg").isDirectory
    }

    /** The device test's lists are the app's. */
    @Test fun theDeviceTestReadsEveryPattern() {
        val (dev, shipped) = all.partition { devOnly(it.site) }
        for ((file, found) in listOf(list to shipped, devList to dev)) {
            if (found.isEmpty() && !file.exists()) continue
            val now = HEADER + found.joinToString("") { "${it.site}\t${it.flags}\t${json(it.pattern)}\n" }
            if (System.getenv("TEEMOON_RECORD_PATTERNS") == "1") file.writeText(now)
            assertEquals("a pattern was added, changed or removed: run this class once with TEEMOON_RECORD_PATTERNS=1 and commit ${file.name}", now, if (file.exists()) file.readText() else "")
        }
    }

    private companion object {
        const val REGEX = "kotlin/text/Regex"
        const val OPTION = "kotlin/text/RegexOption"
        const val NO_ICU = 3
        val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val list = File(root, "app/src/sharedTest/patterns/app-patterns.txt")
        val devList = File(root, "app/src/devTools/patterns/dev-patterns.txt")
        const val HEADER = "# Every regular expression of the app: where it is made, its flags, the pattern as JSON. Written by AppPatternsOnIcuTest\n" +
            "# (TEEMOON_RECORD_PATTERNS=1), read on a device by AppPatternsDeviceTest.\n"
        /** The pattern as JSON in plain ASCII controls: a line separator in it is written as its escape. */
        fun json(pattern: String) = JsonPrimitive(pattern).toString().replace(Regex("[\\x7f-\\x9f\\u2028\\u2029]")) { "\\u%04x".format(it.value[0].code) }
        /** As kotlin.text.Regex hands them to Pattern: UNICODE_CASE beside CASE_INSENSITIVE. */
        fun asCompiled(flags: Int) = if (flags and 2 != 0) flags or 64 else flags
    }
}
