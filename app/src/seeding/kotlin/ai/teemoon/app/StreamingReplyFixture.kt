package ai.teemoon.app

// Android-only (no Swift source). Split out of UiTestSeeding.kt; src/seeding like it, so the store build holds no scripted
// reply (tools/check_release_seeds.py). AppState.transportFor reaches the transport only through
// LaunchSeeding.scriptedTransport, which the release no-op (src/seedingOff) answers with null.

/**
 * The streaming fixture (Android-only, for :macrobenchmark's StreamingReplyBenchmark): with `seed_stream_reply`, every
 * turn on a seeded launch is answered by [ScriptedReplyTransport] instead of the wire — through the app's real
 * ChatViewModel → GenerationEngine path (AppState.transportFor is the makeTransport seam), so what is measured is the
 * transcript repainting a long markdown reply as it grows, and nothing leaves the device.
 */
object StreamingReplyFixture {
    /** ~6,000 characters: headings, nested lists, inline code and links, a fenced code block, a table — every block kind the renderer draws. */
    val MARKDOWN: String = buildString {
        append("# Checking an attested reply yourself\n\n")
        append("The short version: the quote binds the **code**, the collateral binds the **platform**, and the signature binds the **reply**. ")
        append("Each of those is a separate check, and each can fail on its own, so it is worth walking through them one at a time.\n\n")
        val sections = listOf("The quote", "The collateral", "The signature", "The build", "The transport", "What is left on faith")
        sections.forEachIndexed { s, title ->
            append("## ${s + 1}. $title\n\n")
            append("This step answers one question and only one. If it passes, you know something specific; if it fails, nothing after it means anything. ")
            append("Read the `$title` section of the report with `attest --raw --section ${s + 1}` and compare it against what the [published build](#build-${s + 1}) says.\n\n")
            append("- Fetch the report over a channel you already trust.\n")
            append("- Check the field named in this step:\n")
            append("  - against the expected value, byte for byte;\n")
            append("  - and against the previous run, so a change is noticed.\n")
            append("- Write down what you checked and when.\n\n")
            if (s == 1) {
                append("```kotlin\n")
                append("val quote = TdxQuote.parse(report.bytes)\n")
                append("require(quote.mrTd.contentEquals(expected.mrTd)) { \"mrtd mismatch\" }\n")
                append("require(quote.mrConfigId.contentEquals(expected.mrConfigId)) { \"config mismatch\" }\n")
                append("val tcb = collateral.tcbStatus(quote.fmspc)\n")
                append("check(tcb == TcbStatus.UP_TO_DATE) { \"platform is $" + "tcb\" }\n")
                append("```\n\n")
            }
            if (s == 2) {
                append("| field | quote | expected | verdict |\n")
                append("|---|---|---|---|\n")
                for (r in 0 until 6) append("| field-$r | 8f3a…c$r | 8f3a…c$r | matches |\n")
                append("\n")
            }
            append("1. Run the check.\n2. Record the result.\n3. Repeat it tomorrow, because collateral expires and a platform that was current can fall behind.\n\n")
            append("> A check you cannot rerun yourself is a claim, not a check.\n\n")
        }
        append("### Summary\n\n")
        append("Attestation proves the measurement cleanly. The silicon is an assumption you inherit, and the chain from the measurement back to source is only as good as the build being reproducible. ")
        append("None of this needs the provider's cooperation after the fact: everything above runs on your own machine, against bytes you fetched yourself.")
    }

    /** The seeded prompt the benchmark types (any prompt gets [MARKDOWN]). */
    const val PROMPT = "how would I check an attested reply myself?"
    /** ~30 tokens/s at a few characters a token: one partial every 33 ms. */
    const val PARTIAL_INTERVAL_MS = 33L
}

/**
 * Plays [text] back as a stream: CUMULATIVE partials (what OpenAiTransport's onPartial delivers), 2–6 characters
 * apart in a fixed rotation (token-sized), one every [intervalMs]. No network, no tools; the turn ends with the whole text.
 */
class ScriptedReplyTransport(private val text: String, private val intervalMs: Long = StreamingReplyFixture.PARTIAL_INTERVAL_MS) : ai.teemoon.inference.GenerationTransport {
    override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<ai.teemoon.inference.Tool>, onPartial: (String) -> Unit): ai.teemoon.inference.TurnResult {
        for (end in partialEnds(text.length)) { kotlinx.coroutines.delay(intervalMs); onPartial(text.substring(0, end)) }
        return ai.teemoon.inference.TurnResult(content = text)
    }

    companion object {
        private val STEPS = intArrayOf(4, 3, 5, 2, 6, 4, 3)
        /** The end offset of each partial: token-sized steps, the last one exactly [length]. */
        fun partialEnds(length: Int): List<Int> {
            val ends = ArrayList<Int>(); var at = 0; var k = 0
            while (at < length) { at = minOf(length, at + STEPS[k++ % STEPS.size]); ends += at }
            return ends
        }
    }
}
