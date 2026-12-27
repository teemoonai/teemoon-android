// protects (android-only, 2026-12-23): Android's own regular-expression engine takes every pattern of the app. One it refuses ends the app
// where the object that holds it is first touched, with a stack that names no pattern; here each is named. AppPatternsOnIcuTest holds the
// list to the compiled classes and asks the same of ICU on the JVM's machine; this asks the phone's.
package ai.teemoon.app

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.regex.Pattern

class AppPatternsDeviceTest {
    /** Where a pattern is made (`class#method`), its flags, the pattern. */
    private val patterns: List<Triple<String, Int, String>> by lazy {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        // dev-patterns.txt is there in a tree with the dev build's sources
        val text = listOf("app-patterns.txt", "dev-patterns.txt").filter { it in assets.list("").orEmpty() }
            .joinToString("") { name -> assets.open(name).use { it.readBytes().decodeToString() } }
        text.split("\n").filter { it.isNotEmpty() && !it.startsWith("#") }.map { line ->
            val (site, flags, pattern) = line.split("\t", limit = 3)
            Triple(site, flags.toInt(), Json.parseToJsonElement(pattern).jsonPrimitive.content)
        }
    }

    @Test fun thisPhoneTakesEveryPattern() {
        assertTrue("the list has ${patterns.size} patterns", patterns.size > 80)
        val refused = patterns.mapNotNull { (site, flags, pattern) -> runCatching { Pattern.compile(pattern, flags) }.exceptionOrNull()?.let { "$site: $it" } }
        assertEquals("patterns this phone refuses", emptyList<String>(), refused)
    }

    /** Each class that makes a pattern as it loads does load: what a user meets, not only the pattern by itself. */
    @Test fun everyObjectThatHoldsAPatternLoads() {
        val holders = patterns.map { it.first }.filter { it.endsWith("#<clinit>") }.map { it.substringBefore('#') }.distinct()
        assertTrue("$holders", "ai.teemoon.confidential.ChatPath" in holders)
        val failed = holders.mapNotNull { name -> try { Class.forName(name); null } catch (e: Throwable) { "$name: ${generateSequence(e) { it.cause }.last()}" } }
        assertEquals("objects that don't load on this phone", emptyList<String>(), failed)
    }
}
