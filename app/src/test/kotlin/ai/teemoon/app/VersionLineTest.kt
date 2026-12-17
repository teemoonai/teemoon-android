// The settings version line's format (backlog #64, the maintainer 2026-12-14). The words are drafts; the maintainer sets the final wording.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Test

class VersionLineTest {
    /** A store build: name and code only. Nothing that varies between two builds of one tag (release-verify compares bytes). */
    @Test fun aReleaseBuildIsNameAndCode() =
        assertEquals("teemoon 1.2.1 (47)", VersionLine.format("1.2.1", 47, devSha = null))

    /** A debug or dev build names the commit it was built from, so the Pixel's build can be told apart. */
    @Test fun aDevBuildAddsTheShortSha() =
        assertEquals("teemoon 1.2.1 (47) · dev a1b2c3d", VersionLine.format("1.2.1", 47, devSha = "a1b2c3d"))

    /** A dev build made where git was absent: the gradle fallback reads "unknown", and a blank sha reads the same. */
    @Test fun aDevBuildWithNoShaSaysUnknown() {
        assertEquals("teemoon 1.2.1 (47) · dev unknown", VersionLine.format("1.2.1", 47, devSha = "unknown"))
        assertEquals("teemoon 1.2.1 (47) · dev unknown", VersionLine.format("1.2.1", 47, devSha = ""))
        assertEquals("teemoon 1.2.1 (47) · dev unknown", VersionLine.format("1.2.1", 47, devSha = "  "))
    }
}
