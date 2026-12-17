// ports: teemoon/Chat/Import/ChatImportWriter.swift (iOS v1.2.1; the one line: a title with text is marked imported)
package ai.teemoon.chat.imports

import ai.teemoon.chat.ChatTitleSource
import ai.teemoon.chat.ChatTitleWrite
import ai.teemoon.chat.imports.ImportTestSupport.full
import ai.teemoon.chat.imports.ImportTestSupport.import
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** iOS design notes (not published), chat titles: a title the importer wrote is `imported`, and no generated title may overwrite it. */
class ImportTitleSourceTest {
    @Test fun everyImportedThreadWithATitleIsMarkedImported() = runTest {
        val store = ListImportStore()
        import(full, store)
        assertEquals(6, store.threads.size)
        for (t in store.threads.values) {
            assertEquals(t.id, ChatTitleSource.IMPORTED.raw, t.titleSource)
            // and the write rule agrees: a generated title would change nothing
            assertNull(t.id, ChatTitleWrite.apply("lisbon weekend", t.title, ChatTitleSource.fromRaw(t.titleSource)))
        }
        assertEquals("Two days in Lisbon", store.threads["near:conv_lisbon"]!!.title)
    }
}
