// ports: teemoon/Presentation/KeyAddCopy.swift @ iOS port pending (1.3)
// ports: teemoon/Presentation/KeyTrustLine.swift @ iOS port pending (1.3)
package ai.teemoon.providers

/**
 * #65 key, provider and model screens, word for word iOS's KeyAddCopy, which says what was approved on 2026-12-26; the rest is
 * DRAFT (docs/flows/65-onboarding-android/DRAFT_STRINGS.md). "End-to-end encrypted" is
 * said of near.ai only; a cloud provider is said to receive what is sent to it.
 */
object KeyAddCopy {
    // The provider list, the autodetect page's own words and the forms' are FirstRunScreensCopy's since 1.2.2; the lines of screens
    // that went (one "add a key" field, the provider search) went with them.
    fun noMatch(query: String) = "nothing called “$query” here. any server that speaks the openai api can be added as custom."

    // B1 / B3 — the key field
    const val PASTE = "paste"
    fun rejectedTitle(provider: String) = "${FirstRunScreensCopy.named(provider)} rejected this key"
    val REJECTED_CHECKLIST = listOf(
        "is it the whole key? copy it again from the key page.",
        "no spaces or line breaks before or after it.",
        "not revoked or expired — the key page shows which keys are live.",
        "the account is set up — some providers want credit on a new account first.",
    )
    const val CHECK_AGAIN = "check again"

    // C1 / C2 / C3 — one "add a key" field
    fun looksLike(provider: String) = "looks like a key for $provider"
    const val WHICH_SERVICE = "which provider is this for?"
    const val OTHER_COMPATIBLE = "another openai-compatible server"
    const val WHICH_BRAVE = "which brave key is this?"
    const val WEB_SEARCH_NAME = KeyService.WEB_SEARCH_NAME

    // Autodetect keys, most providers (1.2.2; the maintainer's call, 2026-12-22): questions, and rows that aren't saved
    fun hintNote(provider: String) = "your text says ${FirstRunScreensCopy.named(provider)}. teemoon can't tell from the key."
    fun hintYes(provider: String) = "yes, $provider"
    fun whichRegion(provider: String) = "which ${FirstRunScreensCopy.named(provider)} account is this for?"
    const val REGION_INTERNATIONAL = "international"
    const val REGION_CHINA = "china"
    const val REGION_NOTE = "this key works for one account. teemoon sends it only to that account."
    const val BRAVE_BOTH = "both"
    /** TalkBack, on the answer the text suggests. */
    const val SUGGESTED = "suggested, not chosen yet"
    fun notAChatKey(never: NeverChatKey) = when (never.why) {
        NeverChatKey.Why.ADMIN -> "not saved. admin keys can't chat."
        NeverChatKey.Why.NO_CHAT_API -> "not saved — ${never.label} has no chat teemoon can use"
        NeverChatKey.Why.NOT_AI -> "not saved — not a key for an ai provider"
        NeverChatKey.Why.ACCOUNT -> "not saved — an account key can't chat"
        NeverChatKey.Why.NEEDS_WORKSPACE_ADDRESS -> "not saved — it needs your workspace's address. add it as a custom server"
        NeverChatKey.Why.ORGANIZATION -> "not saved — an organization key can't chat"
    }
    fun badAddress(problem: PastedAddress.Problem) = when (problem) {
        is PastedAddress.Problem.NotHttps -> "not saved — the address in your text isn't https"
        PastedAddress.Problem.Unreadable -> "not saved — teemoon can't use the address in your text"
        PastedAddress.Problem.Several -> "not saved — your text has two addresses for this key"
    }
    const val ADDRESS_FROM_TEXT = "address from your text"
    /** A key whose start says a provider teemoon knows, at an address that is not its. */
    fun keyOfAnother(provider: String, sentTo: String) = "this key looks like ${FirstRunScreensCopy.article(provider)} ${FirstRunScreensCopy.named(provider)} key, but your text points to $sentTo."
    const val CHECKED_ON_SAVE = "from your text. teemoon checks this key there when you tap save."
    const val NEW_GOOGLE_KEY_REFUSED = "google didn't accept this key. it may not take its newer keys, which start with AQ., at this address"

    // D1 / D2 — several keys
    const val FOUND = "found"
    const val PASTE_AGAIN = "paste other keys"
    fun ignoredLines(n: Int) = if (n == 1) "ignored 1 other line" else "ignored $n other lines"
    /** DRAFT (the review of 2026-12-23): a paste with more keys than the page takes. */
    fun tooManyKeys(shown: Int) = "only the first $shown keys are shown. paste the rest on their own."
    /** TalkBack's one sentence for a paste. */
    fun foundKeys(names: List<String>) = when (names.size) {
        0 -> "found no keys."
        1 -> "found 1 key: ${names[0]}."
        else -> "found ${names.size} keys: ${names.joinToString(", ")}."
    }
    const val BRAVE_WEB_SEARCH_NAME = "brave web search"
    const val A_BRAVE_KEY = "a brave key"
    const val AN_SK_KEY = "an sk- key"
    const val AN_UNRECOGNISED_KEY = "an unrecognised key"
    const val WORKS = "key works"
    fun checking(provider: String) = "checking with $provider…"
    /** The key form's line; [NOT_CHECKED_NVIDIA] is the autodetect row's. */
    const val FORM_NOT_CHECKED_NVIDIA = "not checked. teemoon can only check this NVIDIA key when you send."
    const val NOT_CHECKED_NVIDIA = "not checked — nvidia accepts any key"
    const val NOT_CHECKED_BRAVE_ANSWERS = "not checked — brave answers can only be checked with a paid search"
    const val NOT_CHECKED_WEB_SEARCH = "not checked — teemoon saves a web search key without testing it"
    /** One found key's line (approved 2026-12-27). */
    fun couldNotCheck(provider: String) = "couldn't check this key with ${FirstRunScreensCopy.named(provider)}. you can still save it."
    const val UNKNOWN = "not recognised — add it from the list instead"
    const val MISMATCH = "doesn't match its name"
    const val ALREADY_SAVED = "already saved"
    const val OTHER_COMPATIBLE_NOT_HERE = "not saved here — add it as custom openai-compatible, with its address"
    fun pickOne(provider: String) = "$provider takes one key — pick the one to save"
    /** A key whose provider teemoon has no rule for: the user picks its first model (the maintainer, 2026-12-26). */
    const val CHOOSE_A_MODEL = "choose a model"
    /** Why save is off, for TalkBack on the button: nothing on the page says it. [names]: the providers still without one. */
    fun chooseModelFirst(names: List<String>): String {
        val named = names.map(FirstRunScreensCopy::named)
        return "choose a model for ${if (named.size < 2) named.joinToString("") else named.dropLast(1).joinToString(", ") + " and " + named.last()} before saving"
    }
    fun saveN(n: Int) = if (n == 1) "save 1 key" else "save $n keys"
    /** [old] and [new] as [KeyMask.ending] draws them. */
    fun replace(provider: String, old: String, new: String) = "replace your $provider key $old with $new?"
    /** What TalkBack says of a key drawn in full: never the key. */
    fun keyIsShown(name: String) = "the $name key is shown"
    const val REPLACE_YES = "replace"
    const val KEEP_SAVED = "keep the saved one"

    // E2 — the model browser's star
    const val STAR_NOTE = "star the models you want to switch between."
    const val STAR = "star"
    const val UNSTAR = "remove star"
    const val IN_USE_STAYS = "the model in use stays starred"

    // F1 / F2 — a key at send time
    fun rejectedAtSend(provider: String) = "${FirstRunScreensCopy.named(provider)} rejected your saved key"
    const val NOT_SENT = "your message got no reply. paste a working key and teemoon sends it again."
    /** The keystore refused to store a key: nothing was saved, on a form, the card at send or autodetect. It says all of it. */
    const val COULD_NOT_SAVE_KEY = "couldn't save the api key"
    const val SAVE_AND_SEND_AGAIN = "save and send"
    fun missingAtSend(provider: String) = "no key saved for ${FirstRunScreensCopy.named(provider)}"
    const val MISSING_BODY = "your message is kept. add a key and teemoon sends it."
    /** Opens every place, a phone model and a computer too, so not "another provider". */
    const val SEND_WITH_SOMETHING_ELSE = "send with something else"
    fun getKey(provider: String) = "get $provider api key"
}

/**
 * The key field's footer, the form's own line ([FirstRunScreensCopy.keyStored]): where the secret is kept and where it goes. Do not
 * add "not in teemoon's own files": the encrypted key is a file of the app's, and the Keystore holds the key that opens it. Nor "never
 * leaves this device".
 */
object KeyTrustLine {
    fun text(host: String?): String = FirstRunScreensCopy.keyStored(host?.lowercase())
}
