//  held send, low L-1 (security check of the held-send tip, 2026-12-19): the "couldn't save" notice and the phone
// model its retry goes to ([ChatUiState.noticeModel]) are one value. A write that set or cleared the notice and left the
// model behind kept a stale model under the next notice — its "retry" (retryNoticeGate) asked a model the new notice was
// never about. Every state write that names `notice` names `noticeModel` in the same copy(...), in any shipped source
// file (lows2: not only ChatViewModel.kt), so a new write can't forget it in one place.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NoticeModelPairTest {
    /** Each `copy(` call's argument text, parentheses balanced (string literals in these writes hold no parentheses). */
    private fun copyCalls(src: String): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>()
        var i = src.indexOf("copy(")
        while (i >= 0) {
            var depth = 0; var j = i + "copy".length
            while (j < src.length) {
                when (src[j]) { '(' -> depth++; ')' -> { depth--; if (depth == 0) break } }
                j++
            }
            out += (src.substring(0, i).count { it == '\n' } + 1) to src.substring(i, minOf(j + 1, src.length))
            i = src.indexOf("copy(", i + 1)
        }
        return out
    }

    /** Every shipped source file (lows2): each module's source sets but the tests' — a notice write anywhere is held to it. */
    private fun shippedSources(): List<File> {
        val tests = setOf("test", "testDebug", "androidTest", "sharedTest")
        return File("..").listFiles().orEmpty().filter { File(it, "src").isDirectory && File(it, "build.gradle.kts").isFile }
            .flatMap { module -> File(module, "src").listFiles().orEmpty().filter { it.isDirectory && it.name !in tests } }
            .flatMap { set -> set.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
    }

    @Test fun everyNoticeWriteAlsoWritesItsModel() {
        val files = shippedSources()
        assertTrue("ChatViewModel.kt is among them", files.any { it.path.endsWith("app/src/main/kotlin/ai/teemoon/app/ChatViewModel.kt") })
        assertTrue("every module's main is scanned: ${files.size} files", files.size > 300 && files.any { it.path.contains("providers/src/main") })
        val notice = Regex("""(?<![\w.])notice\s*=(?!=)""")
        val model = Regex("""(?<![\w.])noticeModel\s*=(?!=)""")
        val writes = files.flatMap { f -> copyCalls(f.readText()).filter { (_, call) -> notice.containsMatchIn(call) }.map { (line, call) -> "${f.path}:$line" to call } }
        // not vacuous: the gate-save notice (set with its model), a send, a hold and the retry gate's two writes
        assertTrue("found ${writes.size} notice writes", writes.size >= 5)
        val unpaired = writes.filter { (_, call) -> !model.containsMatchIn(call) }.map { it.first }
        assertEquals("notice writes that leave noticeModel behind", emptyList<String>(), unpaired)
    }

    @Test fun theScannerSeesAWriteThatForgetsTheModel() {
        val forgot = "_state.update { it.copy(notice = GATE_SAVE_FAILED) }\n_state.update { it.copy(notice = null, noticeModel = null) }"
        val calls = copyCalls(forgot)
        assertEquals(2, calls.size)
        assertTrue(Regex("""(?<![\w.])noticeModel\s*=""").containsMatchIn(calls[1].second))
        assertTrue(!Regex("""(?<![\w.])noticeModel\s*=""").containsMatchIn(calls[0].second))
    }
}
