// spec: iOS design notes (not published), chat titles; iOS SchemaV4MigrationTests (a V3 store opens under V4, every row intact, the new field persists)
package ai.teemoon.chat

import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager

/**
 * 3 → 4 on the JVM, with no device: the exported schemas are the stores. The version-3 tables are built from 3.json's own
 * createSql, rows go in, the REAL [ChatDatabase.MIGRATION_3_4] runs (its `execSQL` calls land on SQLite through a proxy of
 * [SupportSQLiteDatabase]), and the result is read back and its `threads` columns compared with 4.json's. The device run of the
 * same (app ChatMigrationTest, MigrationTestHelper) is what validates Room's own identity hash.
 */
class ChatMigrationV4Test {
    private val dir = File("schemas/ai.teemoon.chat.ChatDatabase")
    private fun schema(v: Int) = Json.parseToJsonElement(File(dir, "$v.json").readText()).jsonObject["database"]!!.jsonObject
    private fun entity(v: Int, table: String) = schema(v)["entities"]!!.jsonArray.map { it.jsonObject }.first { it["tableName"]!!.jsonPrimitive.content == table }

    private fun openV3(): Connection {
        val c = DriverManager.getConnection("jdbc:sqlite::memory:")
        c.createStatement().use { st ->
            for (e in schema(3)["entities"]!!.jsonArray.map { it.jsonObject }) {
                val table = e["tableName"]!!.jsonPrimitive.content
                st.execute(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                for (i in e["indices"]?.jsonArray.orEmpty()) st.execute(i.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
            st.execute("INSERT INTO threads (id, title, timestamp) VALUES ('t-1', 'why is the sky blue', 1000)")
            st.execute("INSERT INTO threads (id, title, timestamp) VALUES ('near:conv_lisbon', 'Two days in Lisbon', 2000)")
            st.execute("INSERT INTO threads (id, title, timestamp) VALUES ('t-untitled', NULL, 3000)")
            st.execute("INSERT INTO messages (id, threadId, role, content, timestamp, isE2EE, sourcesJson, generatingTimeMs, status, sentBeforeConfirmed) VALUES ('m-1', 't-1', 'user', 'why?', 1000, 0, NULL, NULL, NULL, NULL)")
            st.execute("INSERT INTO messages (id, threadId, role, content, timestamp, isE2EE, sourcesJson, generatingTimeMs, status, sentBeforeConfirmed) VALUES ('m-2', 't-1', 'assistant', 'rayleigh', 1001, 1, '[{\"url\":\"https://x\"}]', 4200, 'interrupted', NULL)")
        }
        return c
    }

    /** What the migration sees: execSQL runs on [c] and is recorded; nothing else of the interface is used by it. */
    private fun db(c: Connection, ran: MutableList<String>): SupportSQLiteDatabase = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(SupportSQLiteDatabase::class.java)) { _, m, args ->
        if (m.name == "execSQL" && args.size == 1) { ran += args[0] as String; c.createStatement().use { it.execute(args[0] as String) }; null }
        else throw UnsupportedOperationException("the migration called ${m.name}")
    } as SupportSQLiteDatabase

    @Test fun aVersionThreeStoreOpensUnderFourWithEveryRowAndTheOneNewColumn() {
        openV3().use { c ->
            val ran = ArrayList<String>()
            ChatDatabase.MIGRATION_3_4.migrate(db(c, ran))
            assertEquals("one statement, no backfill, no rewrite", listOf("ALTER TABLE `threads` ADD COLUMN `titleSource` TEXT"), ran)

            // every thread and message as it was; titleSource null on all (a title with no source reads as imported)
            c.createStatement().use { st ->
                st.executeQuery("SELECT id, title, timestamp, titleSource FROM threads ORDER BY id").use { r ->
                    val rows = generateSequence { if (r.next()) listOf(r.getString(1), r.getString(2), r.getLong(3), r.getString(4)) else null }.toList()
                    assertEquals(listOf(listOf("near:conv_lisbon", "Two days in Lisbon", 2000L, null), listOf("t-1", "why is the sky blue", 1000L, null),
                        listOf("t-untitled", null, 3000L, null)), rows)
                }
                st.executeQuery("SELECT id, threadId, role, content, timestamp, isE2EE, sourcesJson, generatingTimeMs, status FROM messages ORDER BY id").use { r ->
                    assertTrue(r.next()); assertEquals("why?", r.getString("content")); assertNull(r.getString("status"))
                    assertTrue(r.next()); assertEquals("rayleigh", r.getString("content")); assertEquals(1, r.getInt("isE2EE"))
                    assertEquals("[{\"url\":\"https://x\"}]", r.getString("sourcesJson")); assertEquals(4200L, r.getLong("generatingTimeMs")); assertEquals("interrupted", r.getString("status"))
                }
                // the new column persists what a write stores
                st.execute("UPDATE threads SET titleSource = 'generated' WHERE id = 't-untitled'")
                st.executeQuery("SELECT titleSource FROM threads WHERE id = 't-untitled'").use { r -> assertTrue(r.next()); assertEquals("generated", r.getString(1)) }
            }
        }
    }

    @Test fun theMigratedThreadsTableHasTheColumnsFourJsonDeclares() {
        openV3().use { c ->
            ChatDatabase.MIGRATION_3_4.migrate(db(c, ArrayList()))
            val have = c.createStatement().use { st -> st.executeQuery("PRAGMA table_info(threads)").use { r -> generateSequence { if (r.next()) Triple(r.getString("name"), r.getString("type"), r.getInt("notnull")) else null }.toList() } }
            val want = entity(4, "threads")["fields"]!!.jsonArray.map { it.jsonObject }.map { Triple(it["columnName"]!!.jsonPrimitive.content, it["affinity"]!!.jsonPrimitive.content, if (it["notNull"]?.jsonPrimitive?.content == "true") 1 else 0) }
            assertEquals(want.sortedBy { it.first }, have.sortedBy { it.first })
            assertEquals("titleSource nullable TEXT", Triple("titleSource", "TEXT", 0), have.single { it.first == "titleSource" })
        }
        assertEquals(4, schema(4)["version"]!!.jsonPrimitive.content.toInt())
        // messages and attachments are the same tables in 3 and 4
        for (t in listOf("messages", "attachments")) assertEquals(t, entity(3, t)["createSql"], entity(4, t)["createSql"])
    }
}
