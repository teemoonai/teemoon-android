// ports: teemoon/Providers/KeyPaste.swift @ iOS port pending (1.3) (#65 onboarding, the iOS play line)
package ai.teemoon.providers

/**
 * Finds teemoon's keys in any pasted text: env dumps, .env, yaml, JSON, prose. The rules and every case are
 * conformance/vendor/keypaste.json, its providers beside the presets keyproviders.json (KeyPasteKitTest, KeyProviderTableTest); iOS
 * ports nothing from here — Android parses as those files say.
 * Never return, store or log the raw text — the result holds only the keys found and a count of the other lines
 * (#65 spec: "everything else is dropped and never shown, stored or sent … the screen says only 'ignored N other
 * lines'"). [Found.toString] prints a key's last four only, and never the variable's name
 * or the address (another key can stand in either), so a row in a log or a crash report carries no key.
 *
 * Offsets are UTF-16 units, as NSString's are on iOS, so a range found here is the range the Swift found.
 */
object KeyPaste {

    /** A bare key (no variable name) must be at least this long; prose words never are. */
    const val MIN_BARE_LENGTH = 20
    /** A value after `NAME=` must be at least this long. */
    const val MIN_NAMED_LENGTH = 8

    sealed interface NameMeaning {
        data class Service(val service: KeyService) : NameMeaning
        data object AskBrave : NameMeaning
        data class Server(val server: KeyServer) : NameMeaning
    }

    /** The presets' names first, then [KeyProviderTable]'s. */
    fun meaning(name: String): NameMeaning? = name.uppercase().let { upper -> names[upper] ?: KeyServer.named(upper)?.let { NameMeaning.Server(it) } }

    /** Variable names that say which service a key is for, matched upper-cased. The kit's `names`. */
    val names: Map<String, NameMeaning> = buildMap {
        fun s(svc: KeyService, vararg ns: String) = ns.forEach { put(it, NameMeaning.Service(svc)) }
        s(KeyService.NEAR_AI, "NEAR_AI_API_KEY", "NEARAI_API_KEY", "NEAR_API_KEY", "NEAR_AI_KEY")
        s(KeyService.OPEN_ROUTER, "OPENROUTER_API_KEY", "OPENROUTER_KEY")
        s(KeyService.GROK, "XAI_API_KEY", "XAI_KEY", "GROK_API_KEY", "GROK_KEY")
        s(KeyService.FIREWORKS, "FIREWORKS_API_KEY", "FIREWORKS_KEY", "FIREWORKS_AI_API_KEY")
        s(KeyService.NVIDIA, "NVIDIA_API_KEY", "NVIDIA_KEY", "NVIDIA_NIM_API_KEY")
        s(KeyService.BRAVE_SEARCH, "BRAVE_SEARCH_API_KEY", "BRAVE_SEARCH_KEY")
        s(KeyService.BRAVE_ANSWERS, "BRAVE_ANSWERS_API_KEY", "BRAVE_ANSWERS_KEY")
        put("BRAVE_API_KEY", NameMeaning.AskBrave)
        put("BRAVE_KEY", NameMeaning.AskBrave)
    }

    data class Found(
        /** Empty for [Verdict.NotAChatKey]: nothing uses that secret, so it is not kept. */
        val key: String,
        /** The variable it was under, as written; null for a bare key. */
        val name: String?,
        val verdict: Verdict,
        /** [Verdict.AskSK] and [Verdict.Unknown] only: the answer to offer first, preselected. The user still confirms. */
        val hint: KeyHint? = null,
        /** The region to preselect, here or once [hint] is confirmed. The question still comes. */
        val region: KeyServer.Address? = null,
        /** The key's line, or the one above, says [region] in words. False: only an address or the provider's Chinese name suggests it. */
        val regionSaid: Boolean = false,
    ) {
        sealed interface Verdict {
            data class Service(val service: KeyService) : Verdict
            data object AskBrave : Verdict
            data object AskSK : Verdict
            /** The variable's name says one service and the key's prefix another: shown, never checked. */
            data class Mismatch(val looksLike: KeyPrefix.Guess) : Verdict
            /** Key-shaped, no known prefix, and no name or an unknown FOO_API_KEY. */
            data object Unknown : Verdict
            /** A provider that is not a preset: saved as a custom server at its one address. */
            data class Server(val server: KeyServer) : Verdict
            /** A provider with two regions: the user picks, and the key goes only there. */
            data class AskRegion(val server: KeyServer) : Verdict
            /** The address pasted with the key. Never checked before the user taps save. */
            data class Pasted(val to: KeyDestination) : Verdict
            /** The pasted address can't be used: never checked, never saved, never sent to the name's provider instead. */
            data class BadAddress(val problem: PastedAddress.Problem) : Verdict
            /** Named, never checked, never saved. */
            data class NotAChatKey(val never: NeverChatKey) : Verdict
        }

        override fun toString(): String = "Found(${KeyMask.ending(key)} → ${verdict::class.simpleName})"
    }

    data class Result(
        val found: List<Found>,
        /** Lines with content on which no key was found and no key's address. Their text is gone. */
        val ignoredLines: Int,
    )

    fun parse(text: String): Result = redact(text).result

    /** What the "add several keys" box draws: every pasted line, with only the keys as text. */
    data class Layout(val result: Result, val lines: List<RedactedLine>)

    data class RedactedLine(val segments: List<Segment>) {
        sealed interface Segment {
            /** Any other text: a grey bar this many characters wide. Its characters are never kept. */
            data class Bar(val width: Int) : Segment
            data object Space : Segment
            /** A found key; [found] is its row in `result.found`, null for a repeat. */
            data class Key(val key: String, val found: Int?) : Segment {
                override fun toString() = "Key(${KeyMask.ending(key)}, $found)"
            }
        }
    }

    /** The parse and the redacted drawing in one pass, so a key is drawn sharp exactly where it was found. */
    fun redact(text: String): Layout {
        val found = mutableListOf<Found>()
        val index = HashMap<String, Int>()
        val ignored = HashSet<Int>()
        val usedLines = HashSet<Int>()
        val lines = mutableListOf<RedactedLine>()
        val pasted = text.split(LINE_END).map(::PasteLine)
        val addresses = PastedAddresses(pasted)
        val names = PastedNames(pasted)
        pasted.forEachIndexed { i, line ->
            val (located, broken) = rows(line, { names.hint(i)?.hint }, addresses, usedLines)
            if (located.isEmpty() && line.folded.codePoints().anyMatch(KeyText::isLetterOrNumber)) ignored += i
            val keys = mutableListOf<Triple<IntRange, String, Int?>>()
            for ((range, row) in located) {
                val key = line.folded.substring(range)
                val first = key !in index
                if (first) {
                    index[key] = found.size
                    found += hinted(row, names, i, usedLines)
                }
                // A key that can't chat is drawn as a bar like any other text.
                if (row.key.isNotEmpty()) keys += Triple(range, key, if (first) found.size - 1 else null)
            }
            if (broken || located.isNotEmpty()) names.spend(i)
            lines += RedactedLine(segments(line.folded, keys))
        }
        return Layout(Result(found, (ignored - usedLines).size), lines)
    }

    /** The row with what the words around it say: only ever which answer to offer first. */
    private fun hinted(row: Found, names: PastedNames, line: Int, usedLines: MutableSet<Int>): Found {
        var out = row
        val regions: KeyServer? = when (val v = row.verdict) {
            Found.Verdict.AskSK, Found.Verdict.Unknown -> {
                if (row.name != null) return row
                val said = names.hint(line)?.takeIf { it.hint.fits(if (v == Found.Verdict.AskSK) KeyPrefix.Guess.AskSK else null) } ?: return row
                out = row.copy(hint = said.hint)
                usedLines += said.line
                said.hint.regions
            }
            is Found.Verdict.AskRegion -> v.server
            else -> return row
        }
        regions?.let { names.region(it, line) }?.let { (address, at) ->
            out = out.copy(region = address, regionSaid = names.saysChina(line))
            at?.let { usedLines += it }
        }
        return out
    }

    /**
     * Swift splits on `Character.isNewline`, where "\r\n" is ONE character: CRLF is one line end, never an empty line
     * between (the kit's CRLF case). Empty pieces are kept (`omittingEmptySubsequences: false`).
     */
    private val LINE_END = Regex("\r\n|[\n\r\u000B\u000C\u0085\u2028\u2029]")

    private fun segments(line: String, keys: List<Triple<IntRange, String, Int?>>): List<RedactedLine.Segment> {
        val byStart = LinkedHashMap<Int, Triple<IntRange, String, Int?>>()
        for (k in keys) byStart.putIfAbsent(k.first.first, k)
        val out = mutableListOf<RedactedLine.Segment>()
        var run = 0
        var pendingSpace = false
        fun emit(segment: RedactedLine.Segment) {
            if (pendingSpace && out.isNotEmpty()) out += RedactedLine.Segment.Space
            pendingSpace = false
            out += segment
        }
        fun flushRun() { if (run > 0) { emit(RedactedLine.Segment.Bar(run)); run = 0 } }
        var j = 0
        while (j < line.length) {
            val hit = byStart[j]
            if (hit != null) {
                flushRun()
                emit(RedactedLine.Segment.Key(hit.second, hit.third))
                j = hit.first.last + 1
                continue
            }
            if (line[j] == PasteLine.HIDDEN_INSIDE) { j += 1; continue }
            if (KeyText.isWhitespace(line[j])) { flushRun(); pendingSpace = true } else run += 1
            j += 1
        }
        flushRun()
        return out
    }

    // One line

    // {0,64}, where iOS has *: thousands of dots in one word overflowed the stack of the JVM's matcher, and the paste crashed the app
    private val assignment = Regex("""(?<![A-Za-z0-9_-])["']?([A-Za-z_][A-Za-z0-9_]*)["']?[ \t]*[:=][ \t]*["']?([A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+){0,64})""")
    private val keyRun = Regex("[A-Za-z0-9_-]+")
    /** Never drop the look-behind: without it a line with one dot and no space is searched again from every character (83,000: tens of seconds). */
    private val dottedRun = Regex("""(?<![A-Za-z0-9_-])[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+){1,64}""")
    /**
     * AQ.… (google) or eight or more letters and digits, one dot, and sixteen or more in a row after it. Two dots are a JWT, a host
     * or a version; a short tail is a file name or a host.
     */
    val dottedKey = Regex("""^(?!eyJ)(?:AQ|[A-Za-z0-9]{8,})\.(?!eyJ)(?=[A-Za-z0-9_-]*[A-Za-z0-9]{16})[A-Za-z0-9_-]+$""")
    private val word = Regex("""[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+){0,64}""")
    private val uuid = Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$")
    /** Before a colon these are plain words, not another service's variable, once the line names a provider. */
    private val plainKeyWords = setOf("key", "api_key", "apikey")
    /** Where the word after `=` ends: whitespace, one of " ' , ; } or anything else not ASCII but a look-alike letter. */
    private const val WORD_ENDS = "\"',;}"

    /** Each found key with its range in the line (UTF-16 units), left to right, and whether a key with something hidden in it was passed over. */
    private fun rows(pasted: PasteLine, named: () -> KeyHint?, addresses: PastedAddresses, usedLines: MutableSet<Int>): Pair<List<Pair<IntRange, Found>>, Boolean> {
        val line = pasted.folded
        var broken = false
        val located = mutableListOf<Pair<IntRange, Found>>()
        // positions, not a list of ranges: one long line of words with dots took time by the square of its length
        val claimed = java.util.BitSet(line.length)
        fun claim(from: Int, until: Int) = claimed.set(from, until)
        fun isClaimed(r: IntRange) = claimed.nextSetBit(r.first) in r
        fun isWhole(r: IntRange): Boolean = !pasted.isBroken(r).also { if (it) broken = true }

        if (':' in line || '=' in line) for (m in assignment.findAll(line)) {
            if (isClaimed(m.range)) continue
            val valueGroup = m.groups[2]!!
            val name = m.groups[1]!!.value; val value = valueGroup.value
            val meaning = meaning(name)
            if (meaning == null && !looksLikeVariable(name)) continue   // "key: …" is prose
            if (meaning == null && isPlainWord(name, value, named)) continue
            val end = wordEnd(line, valueGroup.range.last + 1)
            claim(m.range.first, end)
            if (!isWhole(valueGroup.range)) continue
            val reachesTheEnd = line.substring(valueGroup.range.last + 1, end).none { it.isKeyAlnum() }
            assigned(name, value, meaning, reachesTheEnd, addresses, usedLines)?.let { located += valueGroup.range to it }
        }
        if ('.' in line) for (m in dottedRun.findAll(line)) {
            if (isClaimed(m.range)) continue
            val guess = if (isDottedKey(m.value)) KeyPrefix.guess(m.value) else null
            if (guess?.isDefinite == true) {
                claim(m.range.first, m.range.last + 1)
                if (isWhole(m.range)) located += m.range to Found(m.value, null, bare(guess))
            } else if (looksLikeHostOrFile(m.value)) claim(m.range.first, m.range.last + 1)
        }
        for (m in keyRun.findAll(line)) {
            if (m.value.length < MIN_BARE_LENGTH || isClaimed(m.range) || isPlaceholder(m.value)) continue
            val guess = KeyPrefix.guess(m.value) ?: continue
            if (isWhole(m.range)) located += m.range to found(m.value, null, bare(guess))
        }
        if (located.isEmpty() && !broken) {
            loneUnknown(line)?.let { lone ->
                val at = line.indexOf(lone.key)
                return listOf((at until at + lone.key.length) to lone) to false
            }
            unknownBesideAName(line, ::isClaimed, named)?.let { range ->
                return if (isWhole(range)) listOf(range to Found(line.substring(range), null, Found.Verdict.Unknown)) to false else emptyList<Pair<IntRange, Found>>() to true
            }
        }
        return located.sortedBy { it.first.first } to broken
    }

    /** `DeepSeek API KEY: sk-…`, `KIMI: sk-…`. Only for a value that would be a question. */
    private fun isPlainWord(name: String, value: String, named: () -> KeyHint?): Boolean {
        val guess = KeyPrefix.guess(value)
        if (guess != null && guess != KeyPrefix.Guess.AskSK) return false
        val hint = named() ?: return false
        val word = PastedNames.lowered(name)
        return word in plainKeyWords || PastedNames.isName(word, hint)
    }

    /**
     * `智谱 密钥：xxxxxxxx.yyyy`: the line's one long random word, right after "key", the provider's name or a word in another script. A
     * hash, a model id or a link beside a provider's name is not a key.
     */
    private fun unknownBesideAName(line: String, isClaimed: (IntRange) -> Boolean, named: () -> KeyHint?): IntRange? {
        val long = word.findAll(line).filter { m ->
            !isClaimed(m.range) && isKeyShaped(m.value) && !isPlaceholder(m.value) && looksRandom(m.value) && ('.' !in m.value || isDottedKey(m.value))
        }.toList()
        val only = long.singleOrNull()?.takeIf { KeyPrefix.guess(it.value) == null } ?: return null
        val hint = named() ?: return null
        // back over the marks by position, then one copy: a copy for each mark took time by the square of the line
        var end = only.range.first
        while (true) {
            val (start, cp) = lastCharacterBefore(line, end) ?: return null
            if (KeyText.isLetterOrNumber(cp)) { if (cp > 0x7F || end - start > 1) return only.range else break }
            end = start
        }
        val before = PastedNames.lowered(line.substring(0, end))
        val lastWord = before.takeLastWhile { it.isKeyAlnum() || it == '_' }
        return only.range.takeIf { lastWord in plainKeyWords || PastedNames.ends(before, hint) }
    }

    /** [KeyText.lastCharacter] of the first [until] units of [s], read in place. */
    private fun lastCharacterBefore(s: String, until: Int): Pair<Int, Int>? {
        var end = until
        while (end > 0) {
            val cp = s.codePointBefore(end); end -= Character.charCount(cp)
            val mark = when (Character.getType(cp)) {
                Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt() -> true
                else -> false
            }
            if (end == 0 || !mark) return end to cp
        }
        return null
    }

    private fun looksRandom(word: String): Boolean = hasLongRun(word) || uuid.matches(word)

    /** Sixteen or more letters and digits in a row, a digit among them. */
    private fun hasLongRun(word: String): Boolean = word.split('-', '_', '.').any { run -> run.length >= 16 && run.any { it in '0'..'9' } }

    /**
     * `your-key-here`, `sk-xxxxxxxx`: what an example file has where the key goes. Never a value with a long random run in it: that is a key,
     * whatever letters are in it.
     */
    fun isPlaceholder(value: String): Boolean {
        if (hasLongRun(value)) return false
        val words = value.lowercase().split('-', '_', '.').filter { it.isNotEmpty() }; val joined = words.joinToString("")
        return "your" in words && words.any { it.endsWith("key") || it == "token" } || examples.any { it in joined } || words.any { w -> w.length >= 4 && w.all { it == 'x' } }
    }
    private val examples = listOf("yourkey", "yourapikey", "yourtoken", "keyhere", "placeholder", "changeme", "replaceme")

    private fun looksLikeVariable(name: String): Boolean =
        name.contains('_') || (name.length >= 2 && name == name.uppercase() && name.any { it.isLetter() })

    private fun wordEnd(line: String, start: Int): Int {
        var i = start
        while (i < line.length) {
            val c = line[i]
            if (c in WORD_ENDS || KeyText.isWhitespaceOrNewline(c) || (c.code > 0x7F && !PasteLine.isLookAlike(c) && c != PasteLine.HIDDEN_INSIDE)) break
            i += 1
        }
        return i
    }

    /** One dot, and key-shaped on both sides. */
    fun isDottedKey(value: String): Boolean = value.length >= MIN_BARE_LENGTH && value.any { it in '0'..'9' } && dottedKey.matches(value)

    /** api.sk-static-assets.example.com, hf-model.v2.bin: lower case, and no long run of letters and digits in it. */
    private fun looksLikeHostOrFile(word: String): Boolean = word.none { it in 'A'..'Z' } && !hasLongRun(word)

    private fun isKeyShaped(value: String): Boolean = value.length >= MIN_BARE_LENGTH && value.any { it.isLetter() } && value.any { it in '0'..'9' }

    private fun found(key: String, name: String?, verdict: Found.Verdict): Found =
        Found(if (verdict is Found.Verdict.NotAChatKey) "" else key, name, verdict)

    private fun assigned(name: String, value: String, meaning: NameMeaning?, reachesTheEnd: Boolean, addresses: PastedAddresses, usedLines: MutableSet<Int>): Found? {
        if (isPlaceholder(value)) return null   // an example file's, never a key to offer
        if (value.length < MIN_NAMED_LENGTH || ('.' in value && !isDottedKey(value))) return null
        val guess = KeyPrefix.guess(value)
        if (guess is KeyPrefix.Guess.NotAChatKey) return found(value, name, bare(guess))
        // An unknown FOO_KEY or FOO_TOKEN is some other service's; only FOO_API_KEY takes an address or a question.
        val isApiKey = reachesTheEnd && name.uppercase().endsWith("_API_KEY")
        if (meaning != null || isApiKey) addresses.address(name)?.let { (address, lines) ->
            KeyPairing.verdict(name, meaning, guess, address)?.let { usedLines += lines; return Found(value, name, it) }
            addresses.unused(name)
        }
        return when (meaning) {
            is NameMeaning.Service -> Found(value, name, agree(meaning.service, guess))
            NameMeaning.AskBrave ->
                if (guess == null || guess == KeyPrefix.Guess.AskBrave) Found(value, name, Found.Verdict.AskBrave)
                else Found(value, name, Found.Verdict.Mismatch(guess))
            is NameMeaning.Server -> {
                // Many of these give out plain sk- keys, so that says nothing against the name.
                val own = KeyPrefix.Guess.Server(meaning.server)
                if (guess != null && !(guess == KeyPrefix.Guess.AskSK && !meaning.server.onlyItsPrefixes) && guess != own) Found(value, name, Found.Verdict.Mismatch(guess))
                else if (reachesTheEnd) Found(value, name, bare(own)) else null
            }
            // An unknown variable owns its value unless the prefix alone is certain (MY_LLM_KEY=sk-ant-… is Anthropic's).
            null -> if (guess?.isDefinite == true) Found(value, name, bare(guess))
                else if (isApiKey && isKeyShaped(value)) Found(value, name, Found.Verdict.Unknown) else null
        }
    }

    private fun agree(named: KeyService, guess: KeyPrefix.Guess?): Found.Verdict = when {
        guess == null -> Found.Verdict.Service(named)
        guess is KeyPrefix.Guess.Service && guess.service == named -> Found.Verdict.Service(named)
        guess == KeyPrefix.Guess.AskSK && named == KeyService.NEAR_AI -> Found.Verdict.Service(named)
        guess == KeyPrefix.Guess.AskBrave && (named == KeyService.BRAVE_ANSWERS || named == KeyService.BRAVE_SEARCH) -> Found.Verdict.Service(named)
        else -> Found.Verdict.Mismatch(guess)
    }

    private fun bare(guess: KeyPrefix.Guess): Found.Verdict = when (guess) {
        is KeyPrefix.Guess.Service -> Found.Verdict.Service(guess.service)
        KeyPrefix.Guess.AskBrave -> Found.Verdict.AskBrave
        KeyPrefix.Guess.AskSK -> Found.Verdict.AskSK
        is KeyPrefix.Guess.Server -> if (guess.server.asksRegion) Found.Verdict.AskRegion(guess.server) else Found.Verdict.Server(guess.server)
        is KeyPrefix.Guess.NotAChatKey -> Found.Verdict.NotAChatKey(guess.never)
    }

    /** A line that is one key-shaped word and nothing else, with no known prefix. */
    private fun loneUnknown(line: String): Found? {
        var t = KeyText.trimWhitespace(line)
        t = t.dropLastWhile { it in ";,\u3002\uFF61" }   // one copy, however many there are
        t = t.trim { it in "\"'\uFF08\uFF09" }
        val ok = t.length >= MIN_BARE_LENGTH &&
            (t.all(PasteLine::isKeyUnit) || isDottedKey(t)) &&
            t.any { it.isLetter() } && t.any { it.isDigit() } &&
            KeyPrefix.guess(t) == null && !isPlaceholder(t)
        return if (ok) Found(t, null, Found.Verdict.Unknown) else null
    }
}
