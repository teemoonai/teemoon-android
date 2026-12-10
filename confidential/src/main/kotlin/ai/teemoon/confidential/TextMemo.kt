// android-only: the trust ladder's pure parses, kept by their inputs (the send glide, 2026-12-07).
package ai.teemoon.confidential

/**
 * The last few answers of a pure function, by its arguments (the compose YAML texts and what else it reads, compared by value;
 * a key class may compare immutable inputs by identity instead, as EnclaveGrouping's does).
 * AppRoot derives the trust snapshot in composition on the main thread at every change of the session, and a near.ai send
 * changes it many times while the glide runs: each snapshot re-ran the exposure analysis, the in-enclave build's base and the
 * measured configs over the same ~50 KB YAML, twice (the expert sections and the node audit), and every send's refetched
 * record carried the same texts again. On the Pixel that was one 460-545 ms frame per send (SendGlideJankTest, active arm,
 * MainStallWatch). The answers are pure, so the same texts give the same answer: the cache changes when it is computed, never
 * what it says. [ProvenanceParsing]'s image-ref memo is the same rule (7.7 s of main-thread regex, 2026-11-07).
 */
internal class TextMemo<K : Any, V>(private val size: Int = 8) {
    private val entries = LinkedHashMap<K, Any?>(16, 0.75f, true)
    /** How many times the function ran (a miss): the tests read it. */
    @Volatile var computed: Int = 0; private set

    @Synchronized fun get(key: K, compute: () -> V): V {
        if (entries.containsKey(key)) @Suppress("UNCHECKED_CAST") return entries[key] as V
        val value = compute()
        computed++
        entries[key] = value
        if (entries.size > size) entries.remove(entries.keys.first())
        return value
    }
}
