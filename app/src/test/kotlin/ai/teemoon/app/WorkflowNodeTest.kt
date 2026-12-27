// protects (security review of the engine plan, 2026-12-20): near.ai's verifier suites run the pinned modules under node
// (NodeEngine), and bundleRelease depends on :nearai-verifier:test. A workflow that runs the JVM suite or builds a release
// without node 22 fails there (never skips), so every such workflow sets node up, pinned by full commit SHA with its tag beside it.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WorkflowNodeTest {
    private val workflows = File("../.github/workflows").listFiles { f -> f.name.endsWith(".yml") }.orEmpty().sortedBy { it.name }

    /**
     * Every workflow that runs Gradle: today each runs the JVM suite, a unit-test task, a release bundle (which depends on
     * :nearai-verifier:test) or a device suite (whose install builds what needs it), so any Gradle call counts.
     */
    private val needsNode = Regex("""\./gradlew\b""")
    private val setupNode = Regex("""uses: actions/setup-node@([0-9a-f]{40}) # (v4\.\d+\.\d+)\n(?:\s+if: [^\n]+\n)?\s+with:\n\s+node-version: 22\n""")

    @Test fun everyWorkflowThatRunsTheSuiteOrABundleSetsUpPinnedNode22() {
        assertTrue("workflows found", workflows.size >= 4)
        val needing = workflows.filter { needsNode.containsMatchIn(it.readText()) }
        assertEquals(setOf("ci.yml", "device-drift.yml", "release-build.yml", "release-verify.yml", "test.yml"), needing.map { it.name }.toSet())
        for (file in needing) {
            val text = file.readText()
            val setup = setupNode.find(text)
            assertTrue("${file.name}: actions/setup-node pinned by SHA with node-version 22", setup != null)
            // before the first Gradle call
            val firstGradle = Regex("""^[ \t]*(?:run: )?[^#\n]*\./gradlew""", RegexOption.MULTILINE).find(text)!!.range.first   // not in a comment
            assertTrue("${file.name}: node is set up before Gradle runs", setup!!.range.first < firstGradle)
        }
        // one pin across the workflows
        assertEquals(1, needing.map { setupNode.find(it.readText())!!.groupValues[1] }.toSet().size)
    }
}
