package ai.teemoon.chat

/**
 * The ids of the rows a send writes: a question "m-<ms>" and its reply "a-<ms>" (the turn's start time). Neither holds a colon,
 * which is what tells them from an import row's key "<source>:<chat sourceId>:<message sourceId>"
 * ([IncidentExposure.wasImported]); MessageIdsAreNotImportKeysTest holds that over the real writers.
 */
object MessageIds {
    fun question(startMs: Long): String = "m-$startMs"
    fun reply(startMs: Long): String = "a-$startMs"
}
