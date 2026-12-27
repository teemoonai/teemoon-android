//  round 4 (kit sendgate 0.9.11 `relaunched`; Android audit round 3, M1). Android's counterpart of iOS's KnownMismatches store tests, written
// from handoff/108/108-android.md: the Swift was not read here.
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * protects: one unbound-log rule on both platforms (the ), round 4: the known mismatch survives an app restart. It is kept
 * per provider id and model in a file of its own (not Room), capped at 200 contexts, and a file that can't be read is moved aside and said
 * out loud, never read as "nothing known" in silence.
 */
class KnownMismatchStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private fun file() = File(folder.root, FileKnownMismatchStore.FILE_NAME)
    private val a = KnownFile("a".repeat(40), "prod/a.yaml", "1".repeat(64), bound = false)
    private val b = KnownFile("b".repeat(40), "prod/b.yaml", "2".repeat(64), bound = true)

    @Test fun whatIsSavedIsReadBackByANewStoreForThatProviderAndModelOnly() {
        val known = KnownMismatches(setOf(a, b), KnownRecipe(bound = true))
        FileKnownMismatchStore(file()).save("near-ai|glm-5.1", known)
        // a new store: the process was killed and the app opened again
        val relaunched = FileKnownMismatchStore(file())
        assertEquals(known, relaunched.load("near-ai|glm-5.1"))
        assertTrue("another model of the same provider knows nothing", relaunched.load("near-ai|glm-5.2").isEmpty)
        assertTrue("another provider knows nothing", relaunched.load("other|glm-5.1").isEmpty)
        // the binding of the log that found each file is kept with it
        assertEquals(setOf(false, true), relaunched.load("near-ai|glm-5.1").files.map { it.bound }.toSet())
        // saving the empty set is the switch: the context is gone from the file too
        relaunched.save("near-ai|glm-5.1", KnownMismatches())
        assertTrue(FileKnownMismatchStore(file()).load("near-ai|glm-5.1").isEmpty)
        assertFalse("nothing of the context is left in the file", file().readText().contains("glm-5.1"))
    }

    @Test fun atMostTwoHundredContextsAreKeptAndTheOneBeingSavedIsNeverTheOneDropped() {
        var now = 1_000L
        val store = FileKnownMismatchStore(file(), nowMs = { now })
        val cap = FileKnownMismatchStore.MAX_CONTEXTS
        for (i in 0 until cap) { now += 1; store.save("p|m$i", KnownMismatches(setOf(a))) }
        // an older clock for the one being saved: it is still the one kept, and the oldest OTHER one goes
        now = 0
        store.save("p|new", KnownMismatches(setOf(b)))
        val read = FileKnownMismatchStore(file())
        assertEquals("the one being saved", setOf(b), read.load("p|new").files)
        assertTrue("the oldest other context went", read.load("p|m0").isEmpty)
        assertEquals("the rest stay", cap - 1, (1 until cap).count { !read.load("p|m$it").isEmpty })
    }

    @Test fun aFileThatCannotBeReadIsMovedAsideAndSaidOutLoud() {
        file().writeText("{ not json")
        val said = ArrayList<String>()
        val store = FileKnownMismatchStore(file(), log = { said += it })
        assertTrue(store.load("p|m").isEmpty)
        assertEquals("said once: $said", 1, said.size)
        assertTrue(said.single(), said.single().contains("unreadable") && said.single().contains("lost"))
        assertTrue("the damaged file is kept beside it", File(folder.root, FileKnownMismatchStore.FILE_NAME + ".corrupt").exists())
        assertFalse(file().exists())
        // and the store works from there
        store.save("p|m", KnownMismatches(setOf(a)))
        assertEquals(setOf(a), FileKnownMismatchStore(file()).load("p|m").files)
    }

    /**
     * Round 5 L1 (kit sendgate 0.9.13 unboundCasesRule: "A stored entry that fails to decode is kept under a backup key and never
     * overwritten by the next save"): the FIRST unreadable file is the one kept. Until round 5 a second unreadable file replaced the
     * first beside it.
     */
    @Test fun theFirstUnreadableFileIsKeptAndALaterOneNeverReplacesIt() {
        val aside = File(folder.root, FileKnownMismatchStore.FILE_NAME + ".corrupt")
        file().writeText("{ the first")
        FileKnownMismatchStore(file()).load("p|m")
        assertEquals("{ the first", aside.readText())
        file().writeText("{ the second")
        val said = ArrayList<String>()
        val store = FileKnownMismatchStore(file(), log = { said += it })
        assertTrue(store.load("p|m").isEmpty)
        assertEquals("the first one is still the one kept", "{ the first", aside.readText())
        assertEquals("said: $said", 1, said.size)
        store.save("p|m", KnownMismatches(setOf(a)))
        assertEquals("a save never touches it", "{ the first", aside.readText())
    }

    /** An entry stored before `overflow` existed still decodes, and `overflow` is read back (iOS: "a field added later must be optional"). */
    @Test fun anEntryStoredBeforeOverflowStillDecodesAndOverflowIsReadBack() {
        file().writeText("""{"version":1,"contexts":[{"context":"p|old","savedAt":1,"known":{"files":[{"commit":"${a.commit}","file":"${a.file}","fileSHA256":"${a.fileSHA256}"}]}}]}""")
        val store = FileKnownMismatchStore(file())
        assertEquals(KnownMismatches(setOf(a)), store.load("p|old"))
        store.save("p|new", KnownMismatches(setOf(b), overflow = true))
        assertEquals(KnownMismatches(setOf(b), overflow = true), FileKnownMismatchStore(file()).load("p|new"))
    }

    /**
     * Round 5 M1 (kit: the store "bounds the files kept per context without ever dropping a block (past the bound the context stays
     * blocked until a whole clean comparison)"; iOS KnownMismatches.maxRunning 64, `overflow`). Whoever serves an unbound log chooses how
     * many files it names: the list is bounded, and what doesn't fit is remembered as one fact that only every log seen and every row
     * read and matching ends.
     */
    @Test fun pastSixtyFourFilesNoneEndsTheBlockUntilAWholeCleanComparison() {
        fun pair(i: Int, check: ComposeFileCheck) = ComposeFilePair("%040x".format(i), "prod/f$i.yaml", "s$i", null, listOf("proxy"), check)
        fun scope(bound: Boolean, pairs: List<ComposeFilePair>, logAbsent: Boolean = false) = NearTrustScope(if (bound) DeployLogBinding.Bound else DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG),
            BootLogReplay.Matches, null, emptyList(), LauncherIndex.NotChecked, composeFiles = pairs, logAbsent = logAbsent)
        val bad = ComposeFileCheck.Mismatch("0".repeat(64))
        val many = (0 until 70).map { pair(it, bad) }
        val found = KnownMismatches.settled(KnownMismatches(), listOf(scope(false, many)), everyLogSeen = true)
        assertEquals("the list is bounded", KnownMismatches.MAX_FILES, found.files.size)
        assertEquals("and the rest is remembered, found under no bound log", false, found.overflow)
        assertFalse(found.isEmpty)
        assertEquals("under a bound log the rest is failed evidence", true, KnownMismatches.settled(KnownMismatches(), listOf(scope(true, many)), everyLogSeen = true).overflow)
        // every listed file now matches: those end one by one (the same file, fetched and matching), the rest does not end with them...
        val listedMatch = found.files.map { f -> ComposeFilePair(f.commit, f.file, f.fileSHA256, null, listOf("proxy"), ComposeFileCheck.Matches) }
        val inconclusive = listedMatch + pair(900, ComposeFileCheck.Inconclusive)
        for ((what, scopes, seen) in listOf(
            Triple("a row was not read", listOf(scope(false, inconclusive)), true),
            Triple("the list didn't load", listOf(scope(false, listedMatch)), false),
            Triple("an enclave served no log", listOf(scope(false, listedMatch), scope(false, emptyList(), logAbsent = true)), true),
            Triple("the logs name nothing", listOf(scope(false, emptyList())), true))) {
            val after = KnownMismatches.settled(found, scopes, everyLogSeen = seen)
            assertEquals("$what: the rest stands", false, after.overflow)
            assertFalse(what, after.isEmpty)
        }
        // ...only every log seen and every row read and matching ends it
        assertTrue(KnownMismatches.settled(found, listOf(scope(false, listedMatch)), everyLogSeen = true).isEmpty)
        // and a rest found under a bound log is ended only by bound logs
        val boundRest = found.copy(overflow = true)
        assertEquals(true, KnownMismatches.settled(boundRest, listOf(scope(false, listedMatch)), everyLogSeen = true).overflow)
        assertTrue(KnownMismatches.settled(boundRest, listOf(scope(true, listedMatch)), everyLogSeen = true).isEmpty)
    }
}
