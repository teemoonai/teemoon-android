package ai.teemoon.chat

import android.database.sqlite.SQLiteException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MigrationFailureTest {
    // protects: a chat store that can't be updated stops the app; it is never opened as an empty one.
    @Test fun onlyAMigrationProblemIsAMigrationFailure() {
        assertTrue(ChatDatabase.isMigrationFailure(IllegalStateException("A migration from 1 to 2 was required but not found.")))
        assertTrue(ChatDatabase.isMigrationFailure(RuntimeException("wrapped", IllegalStateException("Migration didn't properly handle: threads"))))
        assertFalse(ChatDatabase.isMigrationFailure(SQLiteException("file is not a database")))
        assertFalse(ChatDatabase.isMigrationFailure(IllegalStateException("unrelated")))
    }
}
