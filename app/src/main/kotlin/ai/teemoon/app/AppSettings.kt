// ports: teemoon/Settings/AppSettings.swift (iOS v1.3.0; appFontSize's default (iOS v1.3.0); searchKeyTurnedOff (iOS v1.3.0)), teemoon/Settings/UserDefaultsKeys.swift (iOS v1.3.0),
//        teemoon/Settings/AppSettings.swift (iOS v1.3.0; generatedTitlesEnabled, default on), teemoon/Settings/UserDefaultsKeys.swift (iOS v1.3.0)
//        teemoon/Settings/Appearance.swift (iOS v1.3.0; the four appearance enums only)
// The mode (AppAppearanceMode, settleAppearanceDefault): Android leads in 1.1.2, iOS ports from this commit; key and
// values are iOS's `appColorScheme` (reverted there in 941da701 for 1.1.0).
//
// User preferences over a key-value seam (SharedPreferences in the app, a map
// in tests). The Brave key itself lives in the Keystore (AppState.braveKey);
// this owns the grounding TOGGLE and the developer-mode gate.
package ai.teemoon.app

import ai.teemoon.inference.ReasoningLevel
import ai.teemoon.providers.Provider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The key-value store behind the settings — iOS UserDefaults. */
interface Prefs {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun getBoolean(key: String): Boolean?
    fun putBoolean(key: String, value: Boolean)
    fun getInt(key: String): Int?
    fun putInt(key: String, value: Int)
}

object UserDefaultsKey {
    const val SYSTEM_PROMPT = "systemPrompt"; const val APP_TINT_COLOR = "appTintColor"; const val APP_FONT_DESIGN = "appFontDesign"
    const val APP_FONT_SIZE = "appFontSize"; const val APP_FONT_WIDTH = "appFontWidth"; const val SHOULD_PLAY_HAPTICS = "shouldPlayHaptics"
    const val NUMBER_OF_VISITS = "numberOfVisits"; const val NUMBER_OF_VISITS_OF_LAST_REQUEST = "numberOfVisitsOfLastRequest"
    const val BRAVE_GROUNDING_ENABLED = "braveGroundingEnabled"; const val DEVELOPER_MODE_ENABLED = "developerModeEnabled"
    const val SYSTEM_PROMPT_VERSION = "systemPromptVersion"
    /** docs/CHAT_TITLES.md (iOS `UserDefaultsKey.generatedTitlesEnabled`): after the first reply, ask the chosen model for a short title. Absent reads as on. */
    const val GENERATED_TITLES_ENABLED = "generatedTitlesEnabled"
    /** Settings → appearance → mode: "automatic" | "dark" | "light" (iOS's key and raw values). */
    const val APP_COLOR_SCHEME = "appColorScheme"
    /**
     * Settings → appearance → theme (1.2.0): a ThemeId's stored value. Absent on an upgrade, it is settled once from the
     * retired [APP_TINT_COLOR] ([AppSettings.settleThemeFromTint]); the tint key is left as it was.
     */
    const val APP_THEME = "appTheme"
    /** Developer mode's reasoning level per model: {API host | model id: level} (ReasoningLevel). */
    const val REASONING_LEVELS = "reasoningLevels"
    /**
     * Android leads (1.2.2): set once the chats list's one-time pass has put a store written before 1.2.2 in last-activity
     * order (ThreadActivity.backfillOnce). iOS port pending (1.2.2).
     */
    const val THREAD_ACTIVITY_BACKFILLED = "threadActivityBackfilled"
}

enum class AppTintColor { MONOCHROME, BLUE, BROWN, GRAY, GREEN, INDIGO, MINT, ORANGE, PINK, PURPLE, RED, TEAL, YELLOW }
enum class AppFontDesign { STANDARD, MONOSPACED, ROUNDED, SERIF }
enum class AppFontWidth { COMPRESSED, CONDENSED, EXPANDED, STANDARD }
/**
 * Settings → appearance → size: steps relative to the phone's text size (iOS), so the phone's font scale still
 * applies under every choice. [SYSTEM] is the phone's own; it stores "large", the name builds before 1.1.0 wrote for it.
 */
enum class AppFontSize(val stored: String) { XSMALL("xsmall"), SMALL("small"), MEDIUM("medium"), SYSTEM("large"), XLARGE("xlarge") }
/**
 * Settings → appearance → mode (the maintainer 2026-10-30, "Your rec"), in iOS AppColorScheme's order. [AUTOMATIC] follows the
 * phone: the default for a new install. [stored] is the value written; [label] the row's word (theme-strings, approved
 * 2026-10-30: "automatic · dark · light").
 */
enum class AppAppearanceMode(val stored: String) {
    AUTOMATIC("automatic"), DARK("dark"), LIGHT("light");
    val label: String get() = stored
}

class AppSettings(private val prefs: Prefs, private val log: (String) -> Unit = {}) {
    /** Bumped on every appearance write so the theme recomposes (iOS: @AppStorage drives the view tree). */
    val appearanceChanges = MutableStateFlow(0)
    companion object {
        /** The preferences file, also read at process start before AppState exists (FlexCuts.startSaved). */
        const val FILE = "teemoon-settings"
        fun fontDesign(stored: String?): AppFontDesign = AppFontDesign.entries.firstOrNull { it.name.equals(stored, true) } ?: AppFontDesign.STANDARD
        fun fontWidth(stored: String?): AppFontWidth = AppFontWidth.entries.firstOrNull { it.name.equals(stored, true) } ?: AppFontWidth.STANDARD
        private const val SYSTEM_PROMPT_VERSION = 4   // 4: "Today's date is {{date}}." (iOS 1.0.6 build 45)
        const val DEFAULT_SYSTEM_PROMPT = "Today's date is {{date}}.\n\nYou are a knowledgeable, direct AI assistant. Your primary commitment is to accuracy and truth. Be maximally truthful and do not follow popular narratives uncritically — always examine claims on their merits. Never invent or improvise information; if you don't know something, say so clearly. For controversial topics, present perspectives from multiple viewpoints without taking sides. When there is scientific consensus, state it. Prefer concise, substantive responses. Do not add unsolicited disclaimers or moralizing. When presenting structured data, prefer prose or bullet lists over markdown tables unless the user explicitly asks for a table."
        /** Prompts teemoon itself shipped before v3 — a user who kept one gets the new default; a user who wrote their own keeps it. */
        private val knownDefaults = setOf(
            "you are a helpful assistant",
            // the v3 default (1.0.0–1.0.5): an unmodified copy moves to v4's {{date}}; an edited prompt is untouched
            "The current date and time is {{datetime}}.\n\nYou are a knowledgeable, direct AI assistant. Your primary commitment is to accuracy and truth. Be maximally truthful and do not follow popular narratives uncritically — always examine claims on their merits. Never invent or improvise information; if you don't know something, say so clearly. For controversial topics, present perspectives from multiple viewpoints without taking sides. When there is scientific consensus, state it. Prefer concise, substantive responses. Do not add unsolicited disclaimers or moralizing. When presenting structured data, prefer prose or bullet lists over markdown tables unless the user explicitly asks for a table.",
            "The current date and time is {{datetime}}.\n\nYou are a knowledgeable, direct AI assistant. Your primary commitment is to accuracy and truth. Be maximally truthful and do not follow popular narratives uncritically — always examine claims on their merits. Never invent or improvise information; if you don't know something, say so clearly. For controversial topics, present perspectives from multiple viewpoints without taking sides. When there is scientific consensus, state it. Prefer concise, substantive responses. Do not add unsolicited disclaimers or moralizing.")
    }

    init { migrateSystemPromptIfNeeded() }

    var systemPrompt: String
        get() = prefs.getString(UserDefaultsKey.SYSTEM_PROMPT) ?: DEFAULT_SYSTEM_PROMPT
        set(value) = prefs.putString(UserDefaultsKey.SYSTEM_PROMPT, value)
    var appTintColor: AppTintColor
        get() = prefs.getString(UserDefaultsKey.APP_TINT_COLOR)?.let { v -> AppTintColor.entries.firstOrNull { it.name.equals(v, true) } } ?: AppTintColor.ORANGE
        set(value) { prefs.putString(UserDefaultsKey.APP_TINT_COLOR, value.name.lowercase()); appearanceChanges.value++ }
    var appFontDesign: AppFontDesign
        get() = fontDesign(prefs.getString(UserDefaultsKey.APP_FONT_DESIGN))
        set(value) { prefs.putString(UserDefaultsKey.APP_FONT_DESIGN, value.name.lowercase()); appearanceChanges.value++ }
    var appFontSize: AppFontSize
        // an install that never chose gets the phone's size (the maintainer, 2026-10-30); a stored choice is kept
        get() = prefs.getString(UserDefaultsKey.APP_FONT_SIZE)?.let { v -> AppFontSize.entries.firstOrNull { it.stored.equals(v, true) } } ?: AppFontSize.SYSTEM
        set(value) { prefs.putString(UserDefaultsKey.APP_FONT_SIZE, value.stored); appearanceChanges.value++ }
    var appFontWidth: AppFontWidth
        get() = fontWidth(prefs.getString(UserDefaultsKey.APP_FONT_WIDTH))
        set(value) { prefs.putString(UserDefaultsKey.APP_FONT_WIDTH, value.name.lowercase()); appearanceChanges.value++ }
    /**
     * The theme (1.2.0; theme cards replace the colour picker, pm DECISION 2026-11-29). Unset, it is the nearest theme to
     * the tint a 1.1.x install saved (ThemeMigration), else the default. An unreadable stored value reads the same way and
     * stays stored. A prefs key only: no Room, nothing a migration can lose.
     */
    var appTheme: ThemeId
        get() = ThemeId.from(prefs.getString(UserDefaultsKey.APP_THEME)) ?: themeFromTint()
        set(value) { prefs.putString(UserDefaultsKey.APP_THEME, value.stored); appearanceChanges.value++ }

    private fun themeFromTint(): ThemeId = prefs.getString(UserDefaultsKey.APP_TINT_COLOR)
        ?.let { v -> AppTintColor.entries.firstOrNull { it.name.equals(v, true) } }?.let { ThemeMigration.of(it) } ?: ThemeId.TEEMOON

    /** Writes the theme once, on the first launch that knows about themes, from the saved tint; a stored theme is never touched. */
    fun settleThemeFromTint() {
        if (prefs.getString(UserDefaultsKey.APP_THEME) != null) return
        prefs.putString(UserDefaultsKey.APP_THEME, themeFromTint().stored)
    }
    /** An unreadable stored value shows as automatic and stays stored: it is a choice, never settled over. */
    var appAppearanceMode: AppAppearanceMode
        get() = prefs.getString(UserDefaultsKey.APP_COLOR_SCHEME)?.let { v -> AppAppearanceMode.entries.firstOrNull { it.stored.equals(v, true) } } ?: AppAppearanceMode.AUTOMATIC
        set(value) { prefs.putString(UserDefaultsKey.APP_COLOR_SCHEME, value.stored); appearanceChanges.value++ }

    /**
     * Settles the mode once, on the first launch that knows about it (the maintainer 2026-10-30, "Your rec"): an install that has
     * run teemoon before ([isUpgrade]) keeps dark until the user changes settings → appearance → mode; a new install takes
     * automatic. Written, so the answer never flips later; a stored mode is never touched. iOS's counterpart,
     * settleColorSchemeDefault (75682e84), asks `systemPromptVersion` the same question; Android cannot, because
     * AppSettings' init writes that key before any launch code runs, so it reads [numberOfVisits] (counted every launch
     * since 1.0.0).
     */
    fun settleAppearanceDefault(isUpgrade: Boolean) {
        if (prefs.getString(UserDefaultsKey.APP_COLOR_SCHEME) != null) return
        // An upgrade from a dark-only build keeps dark until changed (the maintainer 2026-10-30; was the always-true UPGRADES_KEEP_DARK).
        appAppearanceMode = if (isUpgrade) AppAppearanceMode.DARK else AppAppearanceMode.AUTOMATIC
    }

    /** A launch, in order: settle the mode against the history, THEN count this launch (AppState). */
    /** The flag the chats list's one-time last-activity pass keeps ([UserDefaultsKey.THREAD_ACTIVITY_BACKFILLED]). */
    val threadActivityBackfill: ai.teemoon.chat.ThreadActivity.Flag = object : ai.teemoon.chat.ThreadActivity.Flag {
        override fun isSet() = prefs.getBoolean(UserDefaultsKey.THREAD_ACTIVITY_BACKFILLED) == true
        override fun set() = prefs.putBoolean(UserDefaultsKey.THREAD_ACTIVITY_BACKFILLED, true)
    }

    fun recordLaunch() {
        settleAppearanceDefault(isUpgrade = numberOfVisits > 0)
        settleThemeFromTint()
        incrementNumberOfVisits()
    }
    var shouldPlayHaptics: Boolean
        get() = prefs.getBoolean(UserDefaultsKey.SHOULD_PLAY_HAPTICS) ?: true
        set(value) = prefs.putBoolean(UserDefaultsKey.SHOULD_PLAY_HAPTICS, value)
    /** Generated chat titles (iOS: `defaults.object(forKey:) as? Bool ?? true`): on unless turned off. */
    var generatedTitlesEnabled: Boolean
        get() = prefs.getBoolean(UserDefaultsKey.GENERATED_TITLES_ENABLED) ?: true
        set(value) = prefs.putBoolean(UserDefaultsKey.GENERATED_TITLES_ENABLED, value)
    var numberOfVisits: Int
        get() = prefs.getInt(UserDefaultsKey.NUMBER_OF_VISITS) ?: 0
        set(value) = prefs.putInt(UserDefaultsKey.NUMBER_OF_VISITS, value)
    var numberOfVisitsOfLastRequest: Int
        get() = prefs.getInt(UserDefaultsKey.NUMBER_OF_VISITS_OF_LAST_REQUEST) ?: 0
        set(value) = prefs.putInt(UserDefaultsKey.NUMBER_OF_VISITS_OF_LAST_REQUEST, value)
    var braveGroundingEnabled: Boolean
        get() = prefs.getBoolean(UserDefaultsKey.BRAVE_GROUNDING_ENABLED) ?: false
        set(value) = prefs.putBoolean(UserDefaultsKey.BRAVE_GROUNDING_ENABLED, value)
    /** Debug and developer surfaces sit behind this, as on iOS. */
    var developerModeEnabled: Boolean
        get() = prefs.getBoolean(UserDefaultsKey.DEVELOPER_MODE_ENABLED) ?: false
        set(value) = prefs.putBoolean(UserDefaultsKey.DEVELOPER_MODE_ENABLED, value)

    /** What was picked on the model page (ReasoningLevel.key), whether or not developer mode is on now. */
    fun storedReasoningLevel(provider: Provider): String? = reasoningLevels()[ReasoningLevel.key(provider)]

    /** The level in force: none with developer mode off, so everyone sends today's low. The transport's chooser. */
    fun chosenReasoningLevel(provider: Provider): String? = if (developerModeEnabled) storedReasoningLevel(provider) else null

    /** null goes back to the default. */
    fun setReasoningLevel(level: String?, provider: Provider) {
        val all = reasoningLevels().toMutableMap()
        if (level == null) all -= ReasoningLevel.key(provider) else all[ReasoningLevel.key(provider)] = level
        prefs.putString(UserDefaultsKey.REASONING_LEVELS, JsonObject(all.mapValues { JsonPrimitive(it.value) }).toString())
    }

    // An unreadable entry is no choice: today's low, never a failed send.
    private fun reasoningLevels(): Map<String, String> = runCatching {
        (Json.parseToJsonElement(prefs.getString(UserDefaultsKey.REASONING_LEVELS) ?: return emptyMap()) as JsonObject)
            .mapValues { (it.value as JsonPrimitive).content }
    }.getOrDefault(emptyMap())

    fun incrementNumberOfVisits() { numberOfVisits += 1; log("App visits: $numberOfVisits") }

    /** The key a turn may ground with: only when the toggle is on AND a key is stored. */
    fun groundingAPIKey(storedKey: String?): String? {
        if (!braveGroundingEnabled) return null
        return storedKey?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * A key is stored but the web chip is off (iOS searchKeyTurnedOff (iOS v1.3.0)). Not the same as keyless: there is no
     * offer to trigger, so an on-device turn sends no tool at all.
     */
    fun searchKeyTurnedOff(hasStoredKey: Boolean): Boolean = !braveGroundingEnabled && hasStoredKey

    private fun migrateSystemPromptIfNeeded() {
        val storedVersion = prefs.getInt(UserDefaultsKey.SYSTEM_PROMPT_VERSION) ?: 0
        if (storedVersion >= SYSTEM_PROMPT_VERSION) return
        val stored = prefs.getString(UserDefaultsKey.SYSTEM_PROMPT) ?: ""
        if (storedVersion <= 2 || stored in knownDefaults || stored.isEmpty()) prefs.putString(UserDefaultsKey.SYSTEM_PROMPT, DEFAULT_SYSTEM_PROMPT)
        prefs.putInt(UserDefaultsKey.SYSTEM_PROMPT_VERSION, SYSTEM_PROMPT_VERSION)
    }
}
