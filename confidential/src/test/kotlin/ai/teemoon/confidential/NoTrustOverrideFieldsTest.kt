package ai.teemoon.confidential

// Android-only (no Swift source): the 1.2.0 audit's LOW (2026-12-08). ConfidentialSession carried public vars a seeded
// launch wrote (uiTestSeed, uiTestSeededDegraded, uiTestPlantsPendingVerifier, uiTestServices) and attestationState /
// degradeIsHardFailure read them first. 11788f45 took the writers out of the store build, but with R8 off the vars and
// their readers stayed in the release dex: one future release writer would silently override the verdict. The seed now
// reaches the session only through TrustSeedSource, a constructor value whose main implementation is the no-op; the
// mutable one lives in app/src/seeding. This test reads the compiled main classes of this module and fails on any public
// mutable field or setter named like a seed, so the door cannot come back as a field.

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier
import java.util.zip.ZipFile

class NoTrustOverrideFieldsTest {
    // the seed doors, and nearScopeOverride's PUBLIC setter by exact name: the internal one compiles to
    // setNearScopeOverride$confidential and stays the kit vectors' seam (see theScanCatchesAPublicNearScopeOverride)
    private val seedName = Regex("^(uiTest|seed|nearScopeOverride$)", RegexOption.IGNORE_CASE)

    /** Every class compiled from this module's main source set: the directory or jar ConfidentialSession was loaded from. */
    private fun mainClasses(): List<Class<*>> {
        val root = File(ConfidentialSession::class.java.protectionDomain!!.codeSource.location.toURI())
        val names = if (root.isDirectory) root.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }
            .map { it.relativeTo(root).path.replace(File.separatorChar, '/') }.toList()
        else ZipFile(root).use { z -> z.entries().asSequence().map { it.name }.filter { it.endsWith(".class") }.toList() }
        val loader = ConfidentialSession::class.java.classLoader
        return names.filter { it.startsWith("ai/teemoon/confidential/") }
            .map { Class.forName(it.removeSuffix(".class").replace('/', '.'), false, loader) }
    }

    private fun overrides(c: Class<*>): List<String> {
        val fields = c.declaredFields.filter { Modifier.isPublic(it.modifiers) && !Modifier.isFinal(it.modifiers) && seedName.containsMatchIn(it.name) }
            .map { "${c.name}.${it.name} (public mutable field)" }
        val setters = c.declaredMethods.filter { Modifier.isPublic(it.modifiers) && it.parameterCount == 1 && it.name.startsWith("set") &&
            seedName.containsMatchIn(it.name.removePrefix("set")) }
            .map { "${c.name}.${it.name} (public setter)" }
        return fields + setters
    }

    @Test fun noMainClassCarriesAPublicSeedFieldOrSetter() {
        val classes = mainClasses()
        assertTrue("found only ${classes.size} main classes: the scan read the wrong location", classes.size > 50)
        assertTrue("ConfidentialSession itself must be scanned", classes.any { it == ConfidentialSession::class.java })
        assertEquals("a release writer could force the verdict through these; supply seeds through TrustSeedSource (src/seeding)",
            emptyList<String>(), classes.flatMap(::overrides))
    }

    /** The rule's own fixture: the shape the audit found is caught, so an empty list above means none, not a blind scan. */
    @Test fun theScanCatchesTheShapeTheAuditFound() {
        assertEquals(listOf("${Planted::class.java.name}.setUiTestSeed (public setter)"), overrides(Planted::class.java))
    }

    /**
     * The send-gate vectors' read scope (1.2.0 audit, 2026-12-08): ConfidentialSession.nearScopeOverride is internal, so its
     * setter compiles to setNearScopeOverride$confidential and only this module's tests reach it (NoTestDoubleInMainTest
     * keeps main code from assigning it). Made public, any release writer in app could hand the gate a scope of its choosing.
     */
    @Test fun theScanCatchesAPublicNearScopeOverride() {
        assertEquals(listOf("${PlantedScope::class.java.name}.setNearScopeOverride (public setter)"), overrides(PlantedScope::class.java))
    }

    private class Planted { @Suppress("unused") var uiTestSeed: String? = null }
    private class PlantedScope { @Suppress("unused") var nearScopeOverride: String? = null }
}
