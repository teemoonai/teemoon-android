package ai.teemoon.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 1.1.1 audit B11: a turn warning reaches the system log, which any app with READ_LOGS and every bug report can read.
 * Some warnings carry text the app did not choose — a verifier's mismatch detail, a fetch error, an exception's message
 * — so in a release build the line names the warning's kind and nothing else, the way iOS's `Logger` redacts its
 * interpolations as `<private>` outside a debugger.
 */
class TurnWarningsTest {
    private val lines = ArrayList<String>()
    private lateinit var savedLogger: (String) -> Unit
    private var savedIncludeText = false

    @Before fun capture() {
        savedLogger = TurnWarnings.logger; savedIncludeText = TurnWarnings.includeText
        TurnWarnings.logger = { lines.add(it) }
    }

    @After fun restore() { TurnWarnings.logger = savedLogger; TurnWarnings.includeText = savedIncludeText }

    @Test fun aReleaseBuildLogsTheKindAndNotTheText() {
        TurnWarnings.includeText = false
        val marker = "MARKER-kettle-B11"
        listOf(
            "[TEE] Content binding MISMATCH — $marker",
            "[TEE] Signature fetch failed: $marker",
            "[context] evaluated only 12 input tokens of an estimated 4000 — $marker",
            "[containment] stripped 1 residual tool-markup fragment(s) $marker",
            "write to deleted thread dropped: java.lang.IllegalStateException: $marker",
            "something new nobody classified: $marker",
        ).forEach(TurnWarnings::log)
        assertEquals(6, lines.size)
        lines.forEach { assertFalse(it, it.contains(marker)) }
        assertEquals(
            listOf("[warning] TEE", "[warning] TEE", "[warning] context", "[warning] containment",
                "[warning] store write dropped", "[warning] other"),
            lines,
        )
    }

    /** A debug build keeps the full line: it is the developer's own phone, and the counts are what the warning is for. */
    @Test fun aDebugBuildKeepsTheText() {
        TurnWarnings.includeText = true
        TurnWarnings.log("[context] evaluated only 12 input tokens")
        assertEquals(listOf("[warning] [context] evaluated only 12 input tokens"), lines)
    }

    /** The release default is what ships: the unit-test variant is debug, so this pins the wiring, not the value. */
    @Test fun theDefaultFollowsTheBuildType() {
        TurnWarnings.includeText = savedIncludeText
        assertTrue(savedIncludeText == isDebugBuild)
    }
}
