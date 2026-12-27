// protects (security review round 3, 2026-12-20): Jetpack JavaScriptEngine's Guava is part of the verifier's engine. It is
// pinned strictly in :nearai-verifier-android (31.1-android, failureaccess 1.0.1), and dependency verification trusts no
// com.google.guava artifact unverified: every one the build resolves is checksummed in gradle/verification-metadata.xml. Android-only
// (no Swift source).
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GuavaPinTest {
    private val repo = File("..").canonicalFile
    private val metadata = File(repo, "gradle/verification-metadata.xml").readText()

    /** Whether a <trust> rule of the metadata lets [group]:[name]:[version] through unverified. */
    private fun trusted(group: String, name: String, version: String): Boolean =
        Regex("""<trust ([^>]*)/>""").findAll(metadata).any { rule ->
            val attrs = Regex("""(\w+)="([^"]*)"""").findAll(rule.groupValues[1]).associate { it.groupValues[1] to it.groupValues[2] }
            val regex = attrs["regex"] == "true"
            fun matches(key: String, value: String) = attrs[key]?.let { if (regex) Regex(it).matches(value) else it == value } ?: true
            matches("group", group) && matches("name", name) && matches("version", version)
        }

    @Test fun noGuavaArtifactIsTrustedUnverified() {
        for ((name, version) in listOf("guava" to "31.1-android", "guava" to "33.7.2-jre", "guava" to "99.0", "failureaccess" to "1.0.1",
                "failureaccess" to "1.0.3", "listenablefuture" to "1.0", "guava-parent" to "31.1-android", "guava-bom" to "33.0.0")) {
            assertTrue("com.google.guava:$name:$version is trusted unverified", !trusted("com.google.guava", name, version))
        }
        // the rule still trusts what it should not have to name (a control: a parser that matched nothing would pass the above)
        assertTrue(trusted("org.jetbrains.kotlin", "kotlin-stdlib", "2.4.10"))
    }

    @Test fun theReviewedGuavaIsChecksummed() {
        for ((name, version) in listOf("guava" to "31.1-android", "failureaccess" to "1.0.1")) {
            assertTrue("$name $version has no checksum", Regex("""<component group="com\.google\.guava" name="$name" version="${Regex.escape(version)}">\s*<artifact name="$name-${Regex.escape(version)}\.jar">\s*<sha256 value="[0-9a-f]{64}"""").containsMatchIn(metadata))
        }
    }

    /**
     * The guava-parent POMs the build resolves from an EMPTY Gradle cache (the plugin classpath and the JRE Guava lines that other
     * tools bring). Round 3 dropped the trust rule and these four were missing, so `./gradlew help` failed verification on a cold
     * cache while a warm one hid it. Each sha256 was generated from an empty GRADLE_USER_HOME and its sha1 checked against Maven
     * Central (the maintainer's review, round 4, 2026-12-20).
     */
    @Test fun theColdCacheGuavaParentPomsAreChecksummed() {
        val expected = mapOf(
            "33.2.1-jre" to "9095f6d8ee3765950207510785830cc2280e781067915fa99cfe1740d4865c14",
            "33.3.1-jre" to "55441db27e8869dfefe053059bdf478bdc7e95585642bf391f0023345fd56287",
            "33.4.0-jre" to "3a499ed34a0d9ee0f1bcc39230021a1cd4e2f7dd0426ab6844f585465d41dcd7",
            "33.7.2-jre" to "a81570d53c8710355e0216a4405afa93834b17c4cdd0ed9aa8beede3a132bbbe",
        )
        for ((version, sha256) in expected) {
            val v = Regex.escape(version)
            assertTrue("guava-parent $version is not checksummed as $sha256",
                Regex("""<component group="com\.google\.guava" name="guava-parent" version="$v">\s*<artifact name="guava-parent-$v\.pom">\s*<sha256 value="$sha256"""").containsMatchIn(metadata))
        }
    }

    @Test fun theAdapterPinsGuavaStrictly() {
        val build = File(repo, "nearai-verifier-android/build.gradle.kts").readText()
        assertTrue(Regex("""implementation\("com\.google\.guava:guava"\)\s*\{\s*version\s*\{\s*strictly\("31\.1-android"\)""").containsMatchIn(build))
        assertTrue(Regex("""implementation\("com\.google\.guava:failureaccess"\)\s*\{\s*version\s*\{\s*strictly\("1\.0\.1"\)""").containsMatchIn(build))
        assertEquals(listOf("31.1-android"), Regex("""guava:guava"\)\s*\{\s*version\s*\{\s*strictly\("([^"]+)"""").findAll(build).map { it.groupValues[1] }.toList())
    }
}
