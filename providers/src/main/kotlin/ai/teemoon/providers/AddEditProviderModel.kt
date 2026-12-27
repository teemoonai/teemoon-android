// ports: teemoon/Views/Settings/AddEditProviderModel.swift (iOS v1.3.0)
// ports: teemoon/Views/Settings/AddEditProviderModel.swift (iOS v1.3.0; presets matched by presetMatchKey; a probe's list is recorded)
//
// State and policy for the add/edit provider screen: the probe, preset
// switching, the soft-gated save, and server-side model delete. The Compose
// screen is layout over this type — new branching belongs here, not in the
// view. No Android imports: animation, haptics and focus dismissal are
// injected closures, the store is a seam.
package ai.teemoon.providers

import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class AddEditProviderModel(
    val mode: Mode,
    val scope: Scope = Scope.FULL,
    /** The key the form starts with: one the user already entered (the add-a-key flow), or a preview's. */
    val initialKey: String? = null,
    val startsCustom: Boolean = false,
    val customStart: CustomStart = CustomStart.COMPUTER,
    val initialPreset: Provider? = null,
) {
    sealed interface Mode { data object Add : Mode; data class Edit(val provider: Provider) : Mode }

    /**
     * How much of the setup this screen is for. `places & keys` manages
     * PLACES: an endpoint and the credential that opens it. SERVER_AND_KEY
     * drops the model half — save() writes back what setupForEdit loaded, so
     * the equipped set and the active id survive untouched.
     */
    enum class Scope { FULL, SERVER_AND_KEY }

    /**
     * What a custom start is FOR: a machine on your own network is almost
     * never behind TLS, so a computer starts on http; a hosted endpoint is
     * the exact opposite, and http on a public host is a mistake worth not
     * suggesting.
     */
    enum class CustomStart(val title: String, val defaultScheme: EndpointScheme) {
        COMPUTER("connect a computer", EndpointScheme.HTTP), CLOUD_KEY(FirstRunScreensCopy.CUSTOM_SERVER, EndpointScheme.HTTPS)
    }

    /**
     * Which screen this form is (1.2.2, the maintainer's call, 2026-12-22). Adding asks for one thing first — a known provider's
     * key, a computer's address, a server's address — with the rest under "advanced". FULL is every field and action at once:
     * editing a saved setup, and the key-only scope. A custom server is edited in the form it was added in ([opensAsCustomServer]).
     */
    enum class Form { PROVIDER_KEY, COMPUTER, CUSTOM_SERVER, FULL }
    val form: Form get() = when {
        scope == Scope.SERVER_AND_KEY -> Form.FULL
        isEditing -> if (opensAsCustomServer) Form.CUSTOM_SERVER else Form.FULL
        initialPreset != null -> Form.PROVIDER_KEY
        startsCustom -> if (customStart == CustomStart.COMPUTER) Form.COMPUTER else Form.CUSTOM_SERVER
        else -> Form.FULL
    }

    /**
     * A saved setup the custom server form is for: none of the offered providers' (a setup saved from the beta's anthropic preset
     * included), never near.ai's, and a server at home only when it has something that form alone shows — an API or a key header that
     * is not the usual one.
     */
    private val opensAsCustomServer: Boolean
        get() = editingProvider?.let { p ->
            !p.isLocal && !p.isNearAI && Provider.presets.none { it.sameEndpoint(p) } &&
                (!p.isSelfHosted || p.apiChoice != null || p.authHeaderName != null || p.wireFormat == Provider.WireFormat.ANTHROPIC_MESSAGES)
        } == true

    sealed interface ConnState {
        data object Idle : ConnState; data object Testing : ConnState; data object Connected : ConnState
        data class Failed(val kind: EndpointModelCatalog.FailureKind) : ConnState
    }

    /** What the screen needs from the provider store. */
    interface Store {
        val providers: List<Provider>
        var currentProviderID: String?
        fun credential(provider: Provider): String
        fun credential(endpoint: String): String?
        /** Returns the id the setup ACTUALLY lands on: an endpoint already configured folds into that record. */
        fun addProvider(provider: Provider): String
        fun updateProvider(provider: Provider)
        fun removeProvider(provider: Provider)
        /** Throws on a Keystore failure. */
        fun setCredential(apiKey: String, providerID: String)
        /** The key for the address a save is about to put a setup on ([landsOn]), written before the setup is. Throws on a Keystore failure. */
        fun setCredential(apiKey: String, endpoint: String, landsOn: String) = setCredential(apiKey, landsOn)
        /** The save moved a setup from [old]'s address: the key stored there goes, unless another setup is still there. */
        fun leftAddress(old: Provider) {}
    }

    var store: Store? = null

    // MARK: View wiring (injected — this type must not import Compose)
    var onPlayHaptic: (() -> Unit)? = null
    var onAnimatedChange: (() -> Unit) -> Unit = { it() }
    var onDismissEndpointFocus: (() -> Unit)? = null

    // MARK: Network seams (production defaults; tests inject)
    var probeCatalog: EndpointProbe.Catalog = liveCatalog()
    /** The app's one saved copy of every server's list; null in previews. */
    var catalogStore: LiveCatalogStore? = null
    /** Server-side Ollama delete. A seam so performDelete's failure path is testable offline. */
    var deleteModelFromServer: suspend (id: String, baseUrl: String) -> Unit = { id, base -> OllamaAdapter.deleteModel(id, base) }

    // MARK: Form fields
    var name = ""
    /** The last label autofill generated — distinguishes an auto label (safe to refresh) from one the user typed (never overwrite). */
    var autoLabel = ""
    var scheme: EndpointScheme = EndpointScheme.HTTPS
    var endpointHost = ""
    var model = ""
    var apiKey = ""
        // Typing is the fix, so the inline error goes the moment it starts.
        set(value) { if (value != field) { couldNotCheckKey = false; keyRefusal = null }; field = value; if (value.isNotBlank()) keyFieldError = null }
    /** The text last given for the key was not this provider's one key ([KeyEntry]): it was not taken, or, typed, is not asked with and not saved. Until the field changes. */
    var keyRefusal: KeyEntry.Read.Refused? = null; private set
    /** What was in the field from the store: saved for this address already, so only [CredentialHeaders.isSendable] is asked of it. */
    private var storedKey = ""; private var storedAt: String? = null
    private fun stored(key: String) { storedKey = key.trim(); storedAt = server(fullEndpoint) }
    var showAPIKey = false
    /** Inline validation under the key field, set by a save refused for a blank required key. Cleared by typing. */
    var keyFieldError: String? = null
    /** Bumped with [keyFieldError] so the screen moves focus into the key field (and shakes it once). */
    var keyFocusRequest = 0

    // Preset + hidden fields round-tripped through save/edit.
    var selectedPresetName = ""
    var authHeaderName = ""
    var supportsModelBrowsing = false
    var extraParamsList: List<Pair<String, String>> = emptyList()
    var maxMessages: Int? = null
    var hasBuiltInGrounding = false
    var omitSystemPrompt = false
    /** Keys typed per preset name but not yet saved, so switching preset tiles doesn't discard them. Session-only. */
    val typedKeys = HashMap<String, String>()
    /** The Keystore refused the key on save: nothing was saved, and the form is still there with its text. */
    var keySaveError = false
    /** Set when [saveChecked] saved a key whose account has no credit (a 402): the screen says so once, then dismisses. */
    var keySavedNotice: String? = null
    /**
     * The check got no answer about the key (offline, a timeout, a 5xx): nothing is saved, and the form offers "try again" and
     * [saveWithoutChecking] in place (1.2.2; it was an alert after a silent save). Cleared by the next try or an edit of the key.
     */
    var couldNotCheckKey = false; private set
    /** [saveWithoutChecking] can save: everything but the check is there. A provider whose models come with the check has no model yet. */
    val canSaveUnchecked: Boolean get() = couldNotCheckKey && isValid && !missingRequiredKey && !keyRefused
    /** True while [saveChecked]'s key check is out: the save button waits. */
    var checkingKeyForSave = false
    /** The save button is its own progress (#65 MOTION 3): save → checking → a drawn checkmark, then the screen dismisses. */
    enum class SaveButton { SAVE, CHECKING, SAVED }
    val saveButton: SaveButton get() = if (savedByCheck) SaveButton.SAVED else if (checkingKeyForSave) SaveButton.CHECKING else SaveButton.SAVE
    /** Set when [saveChecked] saved: the button shows its checkmark for [DISMISS_AFTER_SAVED_MS] before the screen goes. */
    var savedByCheck = false; private set
    /** Bumped once per refused save: one shake, one error haptic. */
    var keyRejections = 0; private set

    // Which API a custom server speaks (ServerApi: the one place that decides)
    /** What the user chose under "advanced"; null is automatic. Saved, and it wins over the address and the list. */
    var apiChoice: Provider.WireFormat? = null; private set
    /** What "connect" or the save check found, for the base it asked: another address's answer is never this one's. */
    private data class FoundApi(val base: String, val api: Provider.WireFormat?)
    private var found: FoundApi? = null
    /** The "api" row under advanced: every custom server but near.ai's, whose Messages route is read from its address alone. */
    val offersApiChoice: Boolean get() = form == Form.CUSTOM_SERVER && !Provider.isNearAIHost(fullEndpointHost)
    /** The user's choice, then what the address says; null leaves it to the server's list. */
    private val knownApi: Provider.WireFormat? get() = apiChoice.takeIf { offersApiChoice } ?: ServerApi.fromAddress(fullEndpoint)
    /** What is known or was found; null while nothing says ("automatic" stands alone on the row). */
    val resolvedApi: Provider.WireFormat? get() = knownApi ?: found?.takeIf { it.base == normalisedBase }?.api
    /** This form's server is asked which API it speaks: an unknown one, or Anthropic's own. */
    private val asksApi: Boolean get() = form == Form.CUSTOM_SERVER && ServerApi.asks(fullEndpointHost)

    /** The choice under "advanced". What was answered stands, but a refusal or an "unchecked" was about the other way of asking. */
    fun chooseApi(api: Provider.WireFormat?) {
        if (api == apiChoice) return
        apiChoice = api; couldNotCheckKey = false; keyFieldError = null
        refused.clear()
        if (conn != ConnState.Connected) conn = ConnState.Idle
    }

    /**
     * The keys each address called wrong while this form was open, by the save's check or by "connect". One is not saved because the
     * address later says nothing: it stays refused until that address takes it (the send-path security review, 2026-12-23; iOS port pending (1.2.2)).
     */
    private val refused = HashSet<Pair<String, String>>()

    private fun learn(base: String, answer: ServerApi.Answer) {
        found = FoundApi(base, answer.api)
        // the header the key was accepted in is the header it is sent in; a Messages send has its own
        if (answer.list is EndpointModelCatalog.ProbeResult.Connected) authHeaderName = answer.authHeaderName.orEmpty()
    }

    /** Set when a confirmed server-side model delete fails: the confirmation promised "can't be undone", so a failure must say so. */
    var modelDeleteError: String? = null
    // Saved "none" state — restored when the user returns to the none preset.
    private var savedNoneName = ""; private var savedNoneEndpoint = ""; private var savedNoneModel = ""; private var savedNoneAPIKey = ""

    // MARK: Connection state (verify-first)
    var conn: ConnState = ConnState.Idle
    var fetchedModels: List<KnownModel> = emptyList()
    /** Set by probe() when the endpoint is detected as Ollama — enables the server-side download and delete affordances. */
    var localKind: LocalServerKind = LocalServerKind.UNKNOWN
    val isOllama: Boolean get() = localKind == LocalServerKind.OLLAMA
    var pendingDelete: KnownModel? = null
    var loadedModelIDs: Set<String> = emptySet()
    /** The model id loaded in Edit mode, so save() can preserve stored capabilities when the model is unchanged. */
    var loadedModel = ""

    /** Only the *definitive* signal is trusted: a 401 from /models means a key is required. A 200 never means "keyless". */
    enum class AuthRequirement { UNKNOWN, NEEDED }
    var authRequirement = AuthRequirement.UNKNOWN

    /**
     * A probe cannot succeed: this endpoint has already answered 401 (LEARNED)
     * or is a measured key-gated host (KNOWN), and the key field is empty.
     */
    val probeBlockedOnMissingKey: Boolean
        get() {
            if (apiKey.trim().isNotEmpty()) return false
            if (authRequirement == AuthRequirement.NEEDED) return true
            val host = fullEndpointHost ?: return false
            return host in ProviderPresets.modelListRequiresKeyHosts
        }

    /** A probe has run to completion at least once for this endpoint — gates the manual model field. */
    var hasProbed = false

    // MARK: Computed
    val editingProvider: Provider? get() = (mode as? Mode.Edit)?.provider
    val editingProviderID: String? get() = editingProvider?.id
    val isEditing: Boolean get() = editingProviderID != null

    /**
     * The port teemoon adds to a typed computer address: the engine's, when none was typed. It is drawn after the address and it
     * is the port asked and saved — it used to be only the placeholder's, so an address typed without touching "what's running on
     * it?" went to port 80. None over https (a proxy's 443), and none after a path: that is a whole address.
     */
    val filledPort: Int?
        get() = engine.port?.takeIf { showsEnginePicker && scheme == EndpointScheme.HTTP && endpointHost.isNotBlank() &&
            !TypedAddress.hasPort(endpointHost) && !TypedAddress.hasPath(endpointHost) }

    val fullEndpoint: String get() = endpointHost.trim().let { if (it.isEmpty()) "" else scheme.prefix + it + (filledPort?.let { p -> ":$p" } ?: "") }
    val fullEndpointURL: URI? get() = fullEndpoint.takeIf { it.isNotEmpty() }?.let { runCatching { URI(it) }.getOrNull()?.takeIf { u -> u.host != null } }
    /** The host OkHttp will reach (Provider.parsedHost) — what the near.ai tiers and the self-hosted pass classify. */
    private val fullEndpointHost: String? get() = fullEndpointURL?.let { Provider.parsedHost(fullEndpoint) }

    /**
     * The entered address reduced to an OpenAI-compatible BASE — no
     * "/chat/completions", no trailing slash, and "/v1" supplied when the user
     * gave only a host and port. THE BARE HOST:PORT CASE IS THE COMMON ONE:
     * `:11434/models` 404s while `:11434/v1/models` answers. Shared by the
     * probe and by save(), and that sharing is the point — two places deriving
     * a URL from one field is how a screen disagrees with itself. Only when
     * the path is EMPTY: a typed path is a decision.
     */
    val normalisedBase: String?
        get() {
            val u = fullEndpointURL ?: return null
            return ServerApi.base(u.toString())
        }
    val probeBaseURL: String? get() = normalisedBase

    /**
     * What [save] stores: the base plus the API's own path. The path is the only record of the wire ([Provider.wireFormat]), so what was
     * chosen, typed or found is what every send speaks; with nothing known it is chat completions (iOS AddEditProviderModel.savedEndpoint,
     * iOS port pending (1.2.2)).
     */
    val savedEndpoint: String
        get() {
            val base = normalisedBase ?: return fullEndpoint
            return ServerApi.endpoint(base, resolvedApi ?: Provider.WireFormat.OPENAI_CHAT)
        }

    val isSelfHosted: Boolean get() = fullEndpointHost?.let { Provider.isPrivateHost(it) } ?: false
    val isValid: Boolean get() = name.isNotBlank() && endpointHost.isNotBlank() && fullEndpointURL != null && (model.isNotBlank() || hadNoModel)
    /** A setup saved without a model: its key and address can still be changed. The first send asks for the model. */
    private val hadNoModel: Boolean get() = isEditing && loadedModel.isBlank()
    /**
     * Whether "save" can be tapped. A known provider's key form waits for its key; everywhere else a filled form saves, and a
     * required key left blank is refused with a line on the field ([missingRequiredKey]).
     */
    val canTapSave: Boolean get() = !checkingKeyForSave && isValid && (form != Form.PROVIDER_KEY || apiKey.isNotBlank())
    /** In SERVER_AND_KEY nothing on screen shows a model, so a disabled save needs this reason while the endpoint has yet to answer. */
    val awaitingFirstModel: Boolean get() = scope == Scope.SERVER_AND_KEY && !isEditing && fullEndpointURL != null && model.isBlank()

    /** The preset whose endpoint matches what's currently entered, if any. */
    val browsablePreset: Provider? get() = Provider.presets.firstOrNull { it.endpoint == scheme.prefix + endpointHost }

    data class EndpointSuggestion(val scheme: EndpointScheme, val hostPath: String) { val id: String get() = hostPath }

    /**
     * Saved endpoints whose host+path contains the typed text; excludes an exact match. Only while adding: an edit that picked
     * another setup's saved address left two setups on one address, and its save wrote this form's key over that setup's
     * (security review; the maintainer's call, 2026-12-22: the edit form offers none).
     */
    val endpointSuggestions: List<EndpointSuggestion>
        get() {
            if (isEditing) return emptyList()
            val typed = endpointHost.trim().lowercase()
            if (typed.isEmpty()) return emptyList()
            val seen = HashSet<String>()
            return (store?.providers ?: emptyList()).mapNotNull { p ->
                val (s, hp) = EndpointScheme.split(p.endpoint)
                val key = hp.lowercase()
                if (!key.contains(typed) || key == typed || !seen.add(key)) return@mapNotNull null
                EndpointSuggestion(s, hp)
            }.take(4)
        }

    val matchedCloudPreset: Provider? get() = Provider.known.firstOrNull { Provider.presetMatchKey(it.endpoint) == Provider.presetMatchKey(fullEndpoint) } ?: Provider.presets.firstOrNull { it.name == selectedPresetName }
    /** Console / keys URL for a matching cloud preset. null for custom / self-hosted. */
    val providerConsoleURL: String? get() = matchedCloudPreset?.signupURL
    val consoleDisplayName: String get() = matchedCloudPreset?.name ?: name.ifEmpty { "provider" }
    val apiKeyPlaceholder: String get() = if (authRequirement == AuthRequirement.NEEDED || missingRequiredKey) "api key — required" else "api key"

    /**
     * Whether the SAVED provider should claim it needs a key: a key is entered,
     * the probe proved auth is required, or it is a cloud endpoint. Hardcoding
     * true here broke machine identity for every keyless self-hosted box.
     */
    val requiresAPIKey: Boolean get() = apiKey.isNotBlank() || authRequirement == AuthRequirement.NEEDED || (!isSelfHosted && !keyIsOptional)

    /**
     * A custom server may take no key ("if it needs one"): one is required only once the server has said so ([authRequirement]).
     * A setup saved without one stays so when edited, or its own save would refuse it; one saved with a key keeps needing one. Never
     * for a known provider's host.
     */
    private val keyIsOptional: Boolean
        get() = Provider.known.none { Provider.parsedHost(it.endpoint) == fullEndpointHost } && (editingProvider?.let { !it.requiresAPIKey } ?: (form == Form.CUSTOM_SERVER))

    /**
     * A setup that claims [requiresAPIKey] cannot be saved without one — new OR edited (iOS + a9ba0ef). A cloud
     * preset fills name, endpoint and model, so save went through with the key field blank and the first message went
     * out with no auth header; clearing the field on an existing setup recreated the same state from settings. Save
     * stays ENABLED — a disabled button explains nothing — and [save] refuses with an inline error on the field.
     * Revoking a key is "delete this setup", on the same screen.
     */
    val missingRequiredKey: Boolean get() = requiresAPIKey && apiKey.isBlank()

    /** "if it needs one", under a custom server's key: not once the server has said it does, and never for a setup or a host that needs its key. */
    val keyMayBeLeftOut: Boolean get() = authRequirement != AuthRequirement.NEEDED && (isSelfHosted || keyIsOptional)

    /** Show the key field only when plausibly needed. Never hidden on a 200 (public /models ≠ keyless). */
    val showKeyField: Boolean get() = apiKey.isNotEmpty() || authRequirement == AuthRequirement.NEEDED || (fullEndpointURL != null && !isSelfHosted)


    /** The model id this endpoint is pinned to when it exposes no model list at all (Brave Answers). */
    val fixedModelID: String? get() = (Provider.presets.firstOrNull { Provider.presetMatchKey(it.endpoint) == Provider.presetMatchKey(fullEndpoint) }?.defaultModelRule as? ModelDefaultRule.Fixed)?.id

    /** Inline model list: with a default RULE only the rule-chosen default; otherwise the first few. */
    val recommendedModels: List<KnownModel>
        get() = if (browsablePreset?.defaultModelRule != null) fetchedModels.firstOrNull { it.id == model }?.let { listOf(it) } ?: emptyList() else fetchedModels.take(3)
    val recommendedModelID: String? get() = browsablePreset?.defaultModelRule?.resolve(fetchedModels)

    /**
     * The model rows the form lists (IMAGES.md §4e "Into a provider's models", teemoon-ios bb2b89cf): opened from a
     * filtered where sheet, only the models that pass its filters by the browser's own predicate — the first few, or
     * all of them. With no filter, as before: the recommended few, or all.
     */
    fun shownModels(showAll: Boolean, filters: Set<ModelBrowserQuery.Filter>): List<KnownModel> {
        if (filters.isEmpty()) return asShown(if (showAll) fetchedModels else recommendedModels)
        val passing = fetchedModels.filter { ModelBrowserListing.satisfies(it, filters, ::tierOf) }
        return asShown(if (showAll) passing else (recommendedModels.filter { it in passing } + passing).distinct().take(3))
    }

    /** How many models "all N models" names: those that pass [filters]. */
    fun modelCount(filters: Set<ModelBrowserQuery.Filter>): Int =
        if (filters.isEmpty()) fetchedModels.size else fetchedModels.count { ModelBrowserListing.satisfies(it, filters, ::tierOf) }

    private fun tierOf(m: KnownModel): NearAIModelCatalog.Confidentiality? = if (showsInlineTiers) NearAIModelCatalog.confidentiality(m.id) else null

    /**
     * near.ai's tier badges and notes ("end-to-end encrypted"), by the Where sheet's own rule on the endpoint this form would save
     * ([WhereProviderPresentation.showsConfidentialityTags]): never while it is a Messages path, which seals nothing (1.2.2 security
     * review, backlog #23). The host alone said yes to `cloud-api.near.ai/v1/messages`.
     */
    val showsInlineTiers: Boolean get() = WhereProviderPresentation.showsConfidentialityTags(savedEndpoint)

    /** A row as this form may draw it: no tier note where no tier is shown ([LiveCatalogStore.asServed]'s rule). */
    private fun asShown(models: List<KnownModel>): List<KnownModel> = if (showsInlineTiers) models else models.map { if (it.confidentialityNote == null) it else it.copy(confidentialityNote = null) }

    fun failureMessage(kind: EndpointModelCatalog.FailureKind): String = EndpointProbe.failureMessage(kind)

    // The key form (1.2.2)

    /** The provider's name as the screens write it; a custom server has none, so its host. */
    val providerWord: String get() = matchedCloudPreset?.name?.lowercase() ?: fullEndpointHost ?: "this server"

    /**
     * The key field's footer: where a key is kept and the one host it is sent to. Always on the main form. While the form says the
     * key was refused (by a save or by "connect") or couldn't be checked, nothing is stored, and the footer says that instead: it
     * read "stored in the android keystore" under both (security review, 2026-12-22).
     */
    val keyFooter: String
        get() = if (showsRejectedChecklist || keyRefused || couldNotCheckKey) FirstRunScreensCopy.nothingSaved(fullEndpointHost) else FirstRunScreensCopy.keyStored(fullEndpointHost)

    /**
     * The full form's key sentence (a saved setup's edit, the key-only scope), as [keyFooter] decides it: where the key is kept and
     * the one host it goes to; "nothing was saved" while the form says the key was refused or couldn't be checked. It read "stored
     * in the android keystore" under both (security review, 2026-12-22). Null while a line on the field says a key is missing, or
     * no key field shows.
     */
    val fullFormKeyFooter: String?
        get() = when {
            !showKeyField -> null
            showsRejectedChecklist || keyRefused || couldNotCheckKey -> FirstRunScreensCopy.nothingSaved(fullEndpointHost)
            keyFieldError != null -> null
            else -> KeyTrustLine.text(fullEndpointHost)
        }

    val rejectedTips: String get() = matchedCloudPreset?.let { FirstRunScreensCopy.rejectedTips(it.name.lowercase()) } ?: FirstRunScreensCopy.REJECTED_TIPS_CUSTOM

    /** Said on the form where no check can say a key is wrong (NVIDIA, Brave Answers), instead of a check that proves nothing. */
    val notCheckedLine: String?
        get() = when {
            fixedModelID != null -> KeyAddCopy.NOT_CHECKED_BRAVE_ANSWERS.takeIf { fixedKeyConfirmed == null || fixedKeyConfirmed != apiKey.trim() }
            hasNoKeyCheck -> KeyAddCopy.FORM_NOT_CHECKED_NVIDIA
            else -> null
        }

    /** The model picked in the browser from the key form: its capabilities are saved with it. Never recorded as the server's list. */
    private var pickedModel: KnownModel? = null
    fun pickStartingModel(m: KnownModel) { model = m.id; pickedModel = m }

    /** The key form's model row: its name as the model browser shows it (never the raw id), or null while the provider's models are still to come from the key. No row for a fixed answer. */
    val showsStartingModel: Boolean get() = form == Form.PROVIDER_KEY && fixedModelID == null
    val startingModelName: String?
        get() {
            val id = model.trim().ifEmpty { return null }
            val named = pickedModel?.takeIf { it.id == id } ?: fetchedModels.firstOrNull { it.id == id }
            // with no list, the name the where chip shows after the save ([WhereProviderPresentation.chipLabel]): one function
            return named?.displayName?.trim()?.ifEmpty { null }?.lowercase() ?: WhereProviderPresentation.plainName(id)
        }

    /**
     * The model browser for the key form's model row: the list this form already has, and the provider's own list behind it, asked
     * with the typed key as "fetch models" asked it. Nothing is recorded in the app's saved lists here — the key isn't saved, and a
     * list filed under it would prune the saved account's (iOS); [save] records what the form holds.
     */
    fun startingModelDoor(): ModelBrowserDoor? {
        val base = probeBaseURL?.takeIf { settleKey(said = false) } ?: return null
        val p = (matchedCloudPreset ?: return null).copy(endpoint = savedEndpoint, model = model)
        val key = apiKey.trim(); val asked = apiKey; val host = fullEndpointURL?.host
        val tiers = WhereProviderPresentation.showsConfidentialityTags(p)
        return ModelBrowserDoor(title = ModelListTitle.name(p), models = fetchedModels, showsConfidentialityTags = tiers, allowsCustomID = !tiers,
            liveLoader = {
                (probeCatalog.liveCatalog(host, base, key, authHeaderName.trim().ifEmpty { null }) as? EndpointModelCatalog.ProbeResult.Connected)?.models
                    ?.also { if (it.isNotEmpty() && apiKey == asked && probeBaseURL == base) fetchedModels = it }
            },
            offersLoader = WhereProviderPresentation.offersLoader(p, key, fetch = EndpointModelCatalog::liveFetch))
    }

    /** The computer on the form as a setup the download screen can pull onto, before it is saved. */
    val computerToDownloadTo: Provider?
        get() = if (!offersServerDownload) null else Provider(id = editingProviderID ?: "unsaved", name = name.ifBlank { fullEndpointURL?.host ?: "" }, endpoint = savedEndpoint, model = model, requiresAPIKey = false)

    // MARK: - Actions

    /**
     * A computer's own name when it was typed; for a bare address, the program that answered there ("ollama"), else the address itself, as
     * the note says it ("connected to 192.168.1.20:8000"). The picker's word is a name only when the person picked it and the check didn't
     * say otherwise: it starts on ollama, so every server that is no known program was saved, and shown in the where sheet, as "ollama".
     */
    val computerLabel: String
        get() {
            val url = fullEndpointURL
            url?.host?.takeIf { h -> h.any { it.isLetter() } && !h.startsWith("[") }?.let { return HostLabel.friendly(it).lowercase() }
            val picked = engine.label.takeIf { engine != ComputerEngine.OTHER }
            return when (localKind) {
                LocalServerKind.OLLAMA -> "ollama"
                LocalServerKind.LM_STUDIO -> "lm studio"
                // nothing typed yet: the field's example. The check can't tell llama.cpp from another server, so that pick stands
                LocalServerKind.UNKNOWN -> if (url == null) picked ?: "computer" else picked?.takeIf { enginePicked && (engine == ComputerEngine.LLAMA_CPP || conn != ConnState.Connected) }
                    ?: (url.host + if (url.port < 0 || url.port == (if (scheme == EndpointScheme.HTTPS) 443 else 80)) "" else ":${url.port}")
            }
        }

    /** The label field's grey example: the picker's word until something has answered at the address, then the name it will be saved with. */
    val computerLabelExample: String
        get() = if (conn == ConnState.Connected || fullEndpointURL?.host?.any { it.isLetter() } == true) computerLabel else engine.label.takeIf { engine != ComputerEngine.OTHER } ?: "computer"

    fun autofillPlaceLabel() {
        val next = PlaceLabel.proposed(currentName = name, lastAuto = autoLabel, presetName = selectedPresetName.ifEmpty { if (form == Form.COMPUTER) computerLabel else if (Provider.isAnthropicHost(fullEndpointHost)) Provider.anthropic.name else "" }, host = fullEndpointURL?.host) ?: return
        name = next; autoLabel = next
    }

    /**
     * The form was left: "cancel", back, another screen over the route. It stays drawn while its sheet slides away and its
     * coroutines run on, so an answer still out must change nothing: a save whose check answered then stored the setup and made
     * it active behind a "cancel" (security review, 2026-12-22). [returned] when the same form is shown again.
     */
    var left = false; private set
    /**
     * How many times the form was left. A save's check counts its own visit: the page is still composed while it slides away, so the
     * same form shown again before the check answers is not left any more, and its answer would save for a visit that was abandoned.
     */
    private var leaves = 0
    fun leave() { if (!left) leaves += 1; left = true; probeRun += 1; if (conn == ConnState.Testing) conn = ConnState.Idle }
    fun returned() { left = false }

    /**
     * The newest probe's number. A probe applies its answer only while it is still the newest AND the form still holds
     * the endpoint and key it asked with: an answer for the endpoint the user just edited away from filled the new
     * endpoint's form with the old one's list and model, and save then paired them (pm's state-machine sweep,
     * 2026-11-06, tier 3; iOS has the same race).
     */
    private var probeRun = 0

    suspend fun probe(select: String? = null, userInitiated: Boolean = false) {
        if (!settleKey(said = userInitiated)) return
        val base = probeBaseURL ?: return
        lastProbeWasAsked = userInitiated
        // the whole address, not only its base: `/v1` and `/v1/messages` are one base and two APIs
        val run = ++probeRun; val askedKey = apiKey; val askedChoice = apiChoice; val askedAddress = fullEndpoint
        fun current() = run == probeRun && probeBaseURL == base && fullEndpoint == askedAddress && apiKey == askedKey && apiChoice == askedChoice
        try {
            val preset = Provider.known.firstOrNull { Provider.presetMatchKey(it.endpoint) == Provider.presetMatchKey(fullEndpoint) }
            val request = EndpointProbe.Request(
                baseURL = base, host = fullEndpointURL?.host, apiKey = apiKey, authHeaderName = authHeaderName.ifEmpty { null },
                isSelfHosted = isSelfHosted, stickyKind = localKind, currentModel = model, preferredModel = select, userInitiated = userInitiated,
                existingModels = fetchedModels, defaultModelRule = preset?.defaultModelRule,
                currentIsThePresets = !isEditing && pickedModel == null && preset != null && model == preset.model,
                guessesFirst = form == Form.COMPUTER || ((isEditing || form == Form.FULL) && isSelfHosted), keyValidationEndpoint = preset?.keyValidationEndpoint,
                asksApi = asksApi, knownApi = knownApi, refusedBefore = (base to askedKey.trim()) in refused)
            if (EndpointProbe.needsNetwork(request)) onAnimatedChange { conn = ConnState.Testing }
            val result = EndpointProbe.run(request, probeCatalog)
            if (current()) {
                fixedKeyConfirmed = if (fixedModelID != null && request.keyValidationEndpoint != null && result.outcome == EndpointProbe.Outcome.Connected) askedKey.trim() else null
                onAnimatedChange { result.found?.let { learn(base, it) }; applyProbe(result) }
                if (askedKey.isNotBlank()) (base to askedKey.trim()).let { if (keyRefused) refused += it else if (conn == ConnState.Connected) refused -= it }
            }
            // a key edit starts no probe of its own: a dropped answer must not leave "testing" spinning
            else if (run == probeRun && conn == ConnState.Testing) onAnimatedChange { conn = ConnState.Idle }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // cancelled (the screen's effect restarted, the form closed): the newest probe must not leave "testing" spinning
            // (security review M3). A newer probe owns the row, so a superseded one leaves it alone.
            if (run == probeRun && conn == ConnState.Testing) onAnimatedChange { conn = ConnState.Idle }
            throw e
        } finally { if (current()) hasProbed = true }
    }

    private fun applyProbe(result: EndpointProbe.Result) {
        localKind = result.kind; loadedModelIDs = result.loaded; fetchedModels = result.models; model = result.selectedModel
        followDetectedEngine(result.kind)
        // The probe only fills the form. It used to record the list here, under whatever key was in the field — so
        // testing a second key and cancelling pruned the SAVED account's list (iOS). [save] records it.
        if (result.authNeeded) authRequirement = AuthRequirement.NEEDED
        // the server answered about this key after all, and refused it: "couldn't check" and its "save without checking" are over
        // (security review, 2026-12-22: a connect or fetch that came back 401 left the offer up, and it saved the refused key)
        if (result.outcome == EndpointProbe.Outcome.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)) couldNotCheckKey = false
        // "connect" tried the key where messages go: refused there without a reason is "couldn't check", the same offer the save makes
        result.keyUnchecked?.let { couldNotCheckKey = it }
        if (result.dismissEndpointFocus) onDismissEndpointFocus?.invoke()
        conn = when (val o = result.outcome) {
            EndpointProbe.Outcome.Idle -> ConnState.Idle
            EndpointProbe.Outcome.Connected -> ConnState.Connected
            is EndpointProbe.Outcome.Failed -> ConnState.Failed(o.kind)
        }
        if (result.shouldAutofillLabel) autofillPlaceLabel()   // after conn: the name asks whether the check connected ([computerLabel])
    }

    /** Every edit of the endpoint field: peel a pasted scheme into the chip, invalidate what the previous endpoint taught us, drop a preset tile the edit walked away from. */
    fun endpointEdited(newValue: String) {
        when {
            newValue.startsWith("https://") -> { endpointHost = newValue.removePrefix("https://"); scheme = EndpointScheme.HTTPS }
            newValue.startsWith("http://") -> { endpointHost = newValue.removePrefix("http://"); scheme = EndpointScheme.HTTP }
            else -> endpointHost = newValue
        }
        forgetServer()
        if (selectedPresetName.isNotEmpty() && Provider.presets.firstOrNull { it.name == selectedPresetName }?.endpoint != fullEndpoint) selectedPresetName = ""
    }

    /** The address asked is another one now: nothing the last one answered counts. An add's list and pick go too; an edit keeps its model. */
    private fun forgetServer() {
        leaveBroughtKeyBehind()
        conn = ConnState.Idle; authRequirement = AuthRequirement.UNKNOWN; hasProbed = false; localKind = LocalServerKind.UNKNOWN; loadedModelIDs = emptySet()
        couldNotCheckKey = false
        // what the last server was found to speak, and the header it took its key in, are its own
        if (form == Form.CUSTOM_SERVER) { found = null; authHeaderName = "" }
        if (form == Form.COMPUTER || form == Form.CUSTOM_SERVER) { fetchedModels = emptyList(); if (!isEditing) model = "" }
    }

    /** The "use https" / "use http" switch and the scheme chip. */
    fun switchScheme(to: EndpointScheme) { if (to != scheme) { scheme = to; forgetServer() } }

    /** Picking a saved endpoint brings its saved key with it; never overwrites a key already typed here. */
    fun applySuggestion(sug: EndpointSuggestion) {
        scheme = sug.scheme; endpointHost = sug.hostPath; forgetServer()
        if (apiKey.isBlank()) store?.credential(sug.scheme.prefix + sug.hostPath)?.takeIf { it.isNotEmpty() }?.let { apiKey = it; stored(it); broughtKey = it; broughtKeyServer = server(fullEndpoint) }
    }

    /**
     * The saved key [applySuggestion] put on the form, and the server it is saved for. The user did not type it, and on the
     * computer form it sits under "advanced", closed: it goes only to that server. An address edited to another scheme, host or
     * port leaves it behind (security review, 2026-12-22: it was sent to whatever address the suggestion was edited into). A key
     * the user typed, here or over this one, is theirs and stays.
     */
    private var broughtKey: String? = null
    private var broughtKeyServer: String? = null

    /** `scheme://host:port` as OkHttp will ask it; null for an address it cannot ask. */
    private fun server(endpoint: String): String? = endpoint.trim().toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }

    /** The edited setup's own key while its address names another server, and whether that was one of the user's own machines ([followToOwnMachine]). */
    private var keyLeftBehind: String? = null
    private var leftOwnMachine = false

    /**
     * The save tap of a setup that moved from one of the user's own machines to another (a new address at home, in a tailnet): its key comes along, as it
     * always did. Nothing asked the new address with it before this tap. To any other address it never does: the save asks for a key.
     */
    private fun followToOwnMachine() {
        val key = keyLeftBehind ?: return
        if (apiKey.isBlank() && leftOwnMachine && isSelfHosted) apiKey = key
    }

    private fun leaveBroughtKeyBehind() {
        val left = keyLeftBehind
        if (left != null && apiKey.isBlank() && server(fullEndpoint) == storedAt) { keyLeftBehind = null; apiKey = left; broughtKey = left; broughtKeyServer = storedAt; return }
        val brought = broughtKey ?: return
        if (apiKey != brought) { broughtKey = null; broughtKeyServer = null; return }
        if (server(fullEndpoint) == broughtKeyServer) return
        if (isEditing && brought.isNotEmpty() && broughtKeyServer == storedAt) { keyLeftBehind = brought; leftOwnMachine = editingProvider?.isSelfHosted == true }
        apiKey = ""; broughtKey = null; broughtKeyServer = null
    }

    /** True when the provider was removed and the screen should dismiss. */
    fun deleteProvider(): Boolean {
        val p = editingProvider ?: return false; val s = store ?: return false
        s.removeProvider(p); return true
    }

    /**
     * Server-side delete of an Ollama model (from a confirmed swipe). A FAILED
     * delete must say so through the same alert mechanism as a Keystore
     * failure on save; the selection is kept (the model is still on the
     * server) and the re-probe still runs so the UI reflects the true state.
     */
    suspend fun performDelete(m: KnownModel) {
        pendingDelete = null
        val base = probeBaseURL ?: return
        try { deleteModelFromServer(m.id, base) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            modelDeleteError = "“${m.displayName}” is still on the server — ${e.message ?: e}"
            probe(); return
        }
        if (model == m.id) model = ""
        onPlayHaptic?.invoke()
        probe()
    }

    // MARK: - Preset / load / save (soft-gate)

    fun applyPresetChange(oldName: String, newName: String) {
        // A typed key belongs to the preset it was typed under — keyed, not carried.
        if (oldName.isNotEmpty()) typedKeys[oldName] = apiKey
        selectedPresetName = newName   // the iOS view's binding does this before calling; here the model owns it
        if (newName.isEmpty()) {
            name = savedNoneName
            val (s, h) = EndpointScheme.split(savedNoneEndpoint); scheme = s; endpointHost = h
            model = savedNoneModel; apiKey = savedNoneAPIKey
            authHeaderName = ""; supportsModelBrowsing = false; extraParamsList = emptyList(); maxMessages = null; hasBuiltInGrounding = false; omitSystemPrompt = false
            conn = ConnState.Idle; fetchedModels = emptyList()
        } else Provider.presets.firstOrNull { it.name == newName }?.let { preset ->
            if (oldName.isEmpty()) { savedNoneName = name; savedNoneEndpoint = fullEndpoint; savedNoneModel = model; savedNoneAPIKey = apiKey }
            apply(preset)
        }
    }

    fun apply(preset: Provider) {
        name = preset.name.lowercase(); autoLabel = name
        val (s, h) = EndpointScheme.split(preset.endpoint); scheme = s; endpointHost = h
        model = preset.model
        authHeaderName = preset.authHeaderName ?: ""; supportsModelBrowsing = preset.supportsModelBrowsing
        extraParamsList = preset.extraParams.toList().sortedBy { it.first }
        // Key, in order of authority: typed for this preset this session → saved for a provider on this endpoint → stored under the preset's own id.
        apiKey = typedKeys[preset.name] ?: store?.credential(preset.endpoint)?.takeIf { it.isNotEmpty() } ?: store?.credential(preset)?.takeIf { it.isNotEmpty() } ?: ""
        stored(store?.credential(preset.endpoint).orEmpty().ifEmpty { store?.credential(preset).orEmpty() })
        maxMessages = preset.maxMessages; hasBuiltInGrounding = preset.hasBuiltInGrounding; omitSystemPrompt = preset.omitSystemPrompt
        conn = ConnState.Idle; fetchedModels = emptyList()
        if (preset.model.isNotEmpty()) autofillPlaceLabel()
    }

    fun loadInitialValues() {
        val provider = editingProvider
        if (provider == null) {
            // Fresh add: default to the first preset NOT already configured — each add is nearly always a different provider.
            // #65 C1: "add a key" hands its key to the form it opens (a preset, or custom for "another openai-compatible server").
            initialPreset?.let { selectedPresetName = it.name; apply(it); initialKey?.let { k -> apiKey = k }; return }
            if (startsCustom) { scheme = customStart.defaultScheme; initialKey?.let { k -> apiKey = k }; return }
            if (selectedPresetName.isEmpty() && endpointHost.isEmpty()) {
                val configured = (store?.providers ?: emptyList()).map { it.name.lowercase() }.toSet()
                selectedPresetName = Provider.presets.firstOrNull { it.name.lowercase() !in configured }?.name ?: Provider.nearAI.name
            }
            return
        }
        name = provider.name
        val (s, h) = EndpointScheme.split(provider.endpoint); scheme = s; endpointHost = h
        model = provider.model; loadedModel = provider.model
        authHeaderName = provider.authHeaderName ?: ""; supportsModelBrowsing = provider.supportsModelBrowsing
        extraParamsList = provider.extraParams.toList().sortedBy { it.first }
        // BOTH lookups: keys are stored per provider INSTANCE, so a key saved from another screen lives under a different id for the same endpoint.
        apiKey = initialKey ?: run {
            val byID = store?.credential(provider) ?: ""
            if (byID.isEmpty()) store?.credential(provider.endpoint) ?: "" else byID
        }
        // as a key a suggestion fills in: it never follows the address to another server by itself
        if (initialKey == null) { stored(apiKey); if (apiKey.isNotEmpty()) { broughtKey = apiKey; broughtKeyServer = storedAt } }
        maxMessages = provider.maxMessages; hasBuiltInGrounding = provider.hasBuiltInGrounding; omitSystemPrompt = provider.omitSystemPrompt
        apiChoice = ServerApi.chosen(provider.apiChoice)
    }

    /** A fresh fetch wins; else, on edit with the model unchanged, preserve what was stored; else unknown — never carry the OLD model's caps onto a new one. */
    fun capabilitiesToSave(trimmedModel: String): ModelCapabilities? {
        pickedModel?.takeIf { it.id == trimmedModel }?.let { return ModelCapabilities.fromCapabilitySet(it.capabilities) }
        fetchedModels.firstOrNull { it.id == trimmedModel }?.let { return ModelCapabilities.fromCapabilitySet(it.capabilities) }
        return if (trimmedModel == loadedModel) editingProvider?.modelCapabilities else null
    }

    /** What one save-time check of the key said (1.1.2). Only REJECTED refuses the save; NO_CREDIT saves with a warning. */
    enum class SaveKeyCheck { ACCEPTED, REJECTED, NO_CREDIT, UNCHECKED }

    /**
     * The key a user-initiated "test connection" just confirmed on a fixed-model preset (Brave Answers), or null. That test is
     * the one authenticated check Brave has — a paid web search the user asked for — so save does not repeat it, and does not
     * call the key "not checked" when this exact key passed it. Any other key (an edit since) gets the alert.
     */
    private var fixedKeyConfirmed: String? = null

    /**
     * [save] behind ONE check of the key against the provider's own list (1.1.2, the maintainer 2026-11-26: "keys save unchecked"). A key
     * the form had already called "key rejected" saved anyway, and failed only at the first send as a developer card. A 401/403 keeps
     * the form open in the rejected state, the key unsaved. Offline, a timeout, a 5xx or a rate limit say nothing about the key:
     * nothing is saved and the form asks ([couldNotCheckKey]: try again, or [saveWithoutChecking]) — 1.2.2, the maintainer's call,
     * 2026-12-22; it used to save and say so in an alert afterwards.
     *
     * Each check asks a URL the app already asks, so there is no new destination:
     * - `{base}/models` (the generic probe; Fireworks' fallback): Fireworks, xAI, custom endpoints;
     * - OpenRouter: /auth/key, which its form's fetch already asks;
     * - near.ai: the attestation report for the setup's model ([nearAttestationReportURL]), asked of a gateway this app verified under an
     *   hour ago, or verifies first ([NearKeyWire], the maintainer's rule, 2026-12-22); one that can't be verified gets no key.
     * A 402 (no credit) saves WITH a warning ([KeySaveCopy.NO_CREDIT]; #66, onboarding map + pm scope change 2026-12-14). It used
     * to count as accepted silently — iOS's reading still — and the user met the 402 at the first send. Not a refusal: the key is
     * real and the user may be about to add credit. But messages WILL fail until they do (OpenRouter's docs: a zero balance still
     * allows free models, a negative one — the 402 — blocks everything), and the copy says so. Android-first; the iOS side is
     * the coordinator's to file.
     * Probed with a fake bearer, 2026-11-26 (coordinator; no real key): near.ai /v1/models 200 with a bad key and 200 with none;
     * near.ai /v1/attestation/report?model=z-ai/glm-5.3-flash 401 with a bad key, 200 with none; Fireworks /inference/v1/models 401;
     * OpenRouter /auth/key 401; xAI /v1/models 400 with a bad key ("incorrect api key", read as UNAUTHORIZED), 401 with none;
     * NVIDIA /v1/models 200 with a bad key. So near.ai is checked on its report, never /models, and NVIDIA is NOT checked at all:
     * a /models check there passes every key and would claim a check that never happened. Do not add one.
     * Skipped: no key. A detected Ollama or LM Studio, whose lists carry no key, has a typed one tried where messages go
     * ([SaveKeyProbe.wireKeyCheck]), as every other server that is no known provider has. Saved with no check, which the
     * form itself says ([notCheckedLine]; #66 — they used to save silently and fail at the first send): NVIDIA (above) and a
     * fixed model with no list (Brave Answers — its only check is a paid search, so save never makes one; a "test connection"
     * the user ran on this same key counts, [fixedKeyConfirmed]). No chat completion is ever sent as a check: it is billable.
     * A key or endpoint edited while the check was out saves nothing on the stale answer.
     */
    suspend fun saveChecked(): Boolean = saveCheckedInner().also { savedByCheck = it }

    /** The form's "save without checking", offered only after a check that got no answer. */
    fun saveWithoutChecking(): Boolean = !left && canSaveUnchecked && save().also { savedByCheck = it; if (it) couldNotCheckKey = false }

    /** The save check's "no" to this key: on the key field, focused, felt once. */
    private fun rejectKey() {
        keyRejections += 1
        onAnimatedChange {
            authRequirement = AuthRequirement.NEEDED
            conn = ConnState.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)
            keyFieldError = failureMessage(EndpointModelCatalog.FailureKind.UNAUTHORIZED)
            keyFocusRequest += 1
        }
    }

    private suspend fun saveCheckedInner(): Boolean {
        keySavedNotice = null
        if (checkingKeyForSave || left) return false
        followToOwnMachine()
        if (!settleKey(said = true)) return false
        onAnimatedChange { couldNotCheckKey = false }
        if (!isValid || missingRequiredKey) return save()
        val base = probeBaseURL ?: return save()
        val key = apiKey.trim()
        if (localKind != LocalServerKind.UNKNOWN && key.isEmpty()) return save()
        // no key to check; a custom server nobody has asked yet is still asked which API it speaks, or the save would guess
        if (key.isEmpty() && !(asksApi && resolvedApi == null)) return save()
        if (fixedModelID != null || hasNoKeyCheck) return save()
        val askedKey = apiKey; val before = conn; val askedChoice = apiChoice; val askedAddress = fullEndpoint; val visit = leaves
        // The save button's own haptics speak for this check; the connection row's must stay silent (iOS merge fix, #65).
        lastProbeWasAsked = false
        checkingKeyForSave = true
        onAnimatedChange { conn = ConnState.Testing }
        var answer: ServerApi.Answer? = null
        val refusedBefore = (base to key) in refused
        val said = try {
            // ollama's and LM Studio's own lists carry no key: a typed one is tried where messages go, and nowhere else
            if (localKind != LocalServerKind.UNKNOWN)
                SaveKeyProbe.wireKeyCheck(base, resolvedApi ?: Provider.WireFormat.OPENAI_CHAT, key, authHeaderName.trim().ifEmpty { null }, probeCatalog, refusedBefore = refusedBefore)
            else if (asksApi) {
                val asked = askForSave(base, key).also { answer = it }
                val listVerdict = ServerApi.verdict(asked)
                // #211 hand check g: an open list takes any key; the server's own chat path says whether this one is taken
                if (listVerdict == SaveKeyCheck.ACCEPTED && key.isNotEmpty() && SaveKeyProbe.checksWire(fullEndpointHost))
                    SaveKeyProbe.wireKeyCheck(base, asked.api ?: resolvedApi ?: Provider.WireFormat.OPENAI_CHAT, key, asked.authHeaderName, probeCatalog, refusedBefore = refusedBefore)
                else listVerdict
            } else checkKeyForSave(base, key, refusedBefore)
        } finally { checkingKeyForSave = false }
        // a key, address or API changed since is not what was checked (the whole address: a path typed onto the same base is another
        // API, and the check was asked in the first one's header); a form that was left saves nothing at all
        if (left || leaves != visit || apiKey != askedKey || probeBaseURL != base || fullEndpoint != askedAddress || apiChoice != askedChoice) { onAnimatedChange { if (conn == ConnState.Testing) conn = ConnState.Idle }; return false }
        answer?.let { learn(base, it) }
        val verdict = if (refusedBefore && said == SaveKeyCheck.UNCHECKED) SaveKeyCheck.REJECTED else said
        if (key.isEmpty()) {
            // nothing was checked: the server wants a key (the field says so), or it is saved as what was found, else chat completions
            onAnimatedChange { conn = before; if (verdict == SaveKeyCheck.REJECTED) authRequirement = AuthRequirement.NEEDED }
            return save()
        }
        if (verdict == SaveKeyCheck.ACCEPTED || verdict == SaveKeyCheck.NO_CREDIT) refused -= base to key
        when (verdict) {
            SaveKeyCheck.REJECTED -> { refused += base to key; rejectKey(); return false }
            // a refusal still on the row was another key's: this one was only not checked
            SaveKeyCheck.UNCHECKED -> { onAnimatedChange { conn = if (before == ConnState.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)) ConnState.Idle else before; couldNotCheckKey = true }; return false }
            SaveKeyCheck.NO_CREDIT -> { conn = ConnState.Failed(EndpointModelCatalog.FailureKind.PAYMENT_REQUIRED); keySavedNotice = KeySaveCopy.NO_CREDIT }
            SaveKeyCheck.ACCEPTED -> conn = ConnState.Connected
        }
        return save()
    }

    /** The save check on a custom server: the same question "connect" asks, in the API the setup is about to be saved with. */
    private suspend fun askForSave(base: String, key: String): ServerApi.Answer = try {
        probeCatalog.askServer(base, key, resolvedApi, authHeaderName.trim().ifEmpty { null })
    } catch (e: CancellationException) { throw e } catch (_: Exception) {
        ServerApi.Answer(resolvedApi, authHeaderName.trim().ifEmpty { null }, EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE))
    }

    /** NVIDIA's /models accepts any key (probed 2026-11-26, [saveChecked]): no check can say a key is wrong there. */
    private val hasNoKeyCheck: Boolean
        get() = Provider.presets.firstOrNull { Provider.presetMatchKey(it.endpoint) == Provider.presetMatchKey(fullEndpoint) }?.id == Provider.nvidia.id ||
            fullEndpointHost == "integrate.api.nvidia.com"

    /**
     * The check itself is [SaveKeyProbe.check] (#65: the same check "add several keys" and the fix-it card ask). The wire
     * is read from [savedEndpoint] (the path the setup saves with, Anthropic's host included): a Messages setup's key is
     * checked as the Messages wire sends it (backlog #23), never as Bearer.
     */
    private suspend fun checkKeyForSave(base: String, key: String, refusedBefore: Boolean): SaveKeyCheck =
        SaveKeyProbe.check(base, fullEndpoint, model, key, authHeaderName.trim().ifEmpty { null }, probeCatalog, wireEndpoint = savedEndpoint, refusedBefore = refusedBefore)

    // Connect a computer (#65 2a, 2c, 3a)

    /** Whether the latest probe was a tap (felt: one haptic, one announcement) or the form's own probe while typing settled (silent). */
    var lastProbeWasAsked = false; private set
    /** "what's running on it?" (#65 2a). Ollama first: the common case, and its trap is said up front. */
    var engine: ComputerEngine = ComputerEngine.OLLAMA; private set
    /** The person chose under "what's running on it?" themselves: what the check finds no longer moves the picker. */
    private var enginePicked = false

    /**
     * #211: the picker said "ollama" while the note said "connected to lm studio". The check found which program answers; unless the
     * person picked one, the picker says the same. The address asked and saved does not move: a port the old pick filled in is
     * written into the address before the pick changes.
     */
    private fun followDetectedEngine(kind: LocalServerKind) {
        if (!showsEnginePicker || enginePicked) return
        val found = when (kind) { LocalServerKind.OLLAMA -> ComputerEngine.OLLAMA; LocalServerKind.LM_STUDIO -> ComputerEngine.LM_STUDIO; else -> return }
        if (found == engine) return
        val was = filledPort
        engine = found
        if (was != null && filledPort != was) endpointHost = "${endpointHost.trim()}:$was"
    }

    /** "what's running on it?": only when adding a computer. */
    val showsEnginePicker: Boolean get() = !isEditing && startsCustom && customStart == CustomStart.COMPUTER

    /**
     * The pick fills the port. A port that was typed gives way to it: the address goes back to its host, and [filledPort] shows
     * the engine's (after a path or over https the port is written in). "other" has no port of its own, so the last one stays,
     * typed now, where it can be changed.
     */
    fun pickEngine(picked: ComputerEngine) {
        enginePicked = true
        if (picked == engine) return
        val was = filledPort
        engine = picked
        endpointHost = when {
            picked.port == null -> if (was != null) "${endpointHost.trim()}:$was" else endpointHost
            !TypedAddress.hasPort(endpointHost) -> endpointHost
            TypedAddress.hasPath(endpointHost) || scheme == EndpointScheme.HTTPS -> picked.withPort(endpointHost)
            else -> TypedAddress.withoutPort(endpointHost)
        }
        forgetServer()
    }

    val endpointPlaceholder: String
        get() = if (showsEnginePicker) ComputerSetupCopy.hostPlaceholder(engine.port ?: 8000) else "api.example.com/v1"

    /** "192.168.1.20:11434": the host and port really asked, the scheme's own port when none was typed or filled. */
    val askedAddress: String
        get() = fullEndpointURL?.let { "${it.host}:${if (it.port >= 0) it.port else if (scheme == EndpointScheme.HTTPS) 443 else 80}" } ?: endpointHost.trim()

    /** The title and tips when nothing answered at a computer's address; other failures keep their line. */
    val nothingAnswered: NothingAnswered?
        get() {
            if (!((startsCustom && customStart == CustomStart.COMPUTER) || isSelfHosted)) return null
            val kind = (conn as? ConnState.Failed)?.kind ?: return null
            if (kind != EndpointModelCatalog.FailureKind.NOTHING_LISTENING && kind != EndpointModelCatalog.FailureKind.OFFLINE) return null
            return ComputerSetupCopy.nothingAnswered(askedAddress, engine.takeIf { showsEnginePicker })
        }

    /** The server wants a key and none is typed: said under the address, and "advanced" opens on the field. */
    val serverNeedsKey: Boolean get() = authRequirement == AuthRequirement.NEEDED && apiKey.isBlank()

    /** Any other failure's one line on the add forms; null when a fuller message says it (nothing answered, a key to add or fix). */
    val connectFailure: String?
        get() = (conn as? ConnState.Failed)?.takeIf { nothingAnswered == null && !serverNeedsKey && it.kind != EndpointModelCatalog.FailureKind.UNAUTHORIZED }?.let { failureMessage(it.kind) }

    /** A key this server refused when asked to connect or save. */
    val keyRefused: Boolean get() = apiKey.isNotBlank() && conn == ConnState.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)

    /** The address asked can be typed and is not being asked: the one "connect" button. */
    val canConnect: Boolean get() = fullEndpointURL != null && conn != ConnState.Testing

    /** The footer under the address: what answered, then the http warning, always while it is http, then where a typed key goes. */
    val addressFooter: String
        get() = listOfNotNull(
            if (conn != ConnState.Connected) FirstRunScreensCopy.CUSTOM_FOOTER.takeIf { form == Form.CUSTOM_SERVER }
                else if (fetchedModels.isEmpty()) ComputerSetupCopy.connectedEmpty(localKind) else ComputerSetupCopy.connected(localKind),
            FirstRunScreensCopy.HTTP_WARNING.takeIf { scheme == EndpointScheme.HTTP },
            keyFooter.takeIf { apiKey.isNotBlank() },
        ).joinToString("\n")

    /** A server that lists no models (none at that path, an odd answer) still works with a model typed by hand (the soft gate). */
    val asksForModelByHand: Boolean
        get() = hasProbed && fetchedModels.isEmpty() && (conn as? ConnState.Failed)?.kind in setOf(EndpointModelCatalog.FailureKind.NO_MODELS_ENDPOINT,
            EndpointModelCatalog.FailureKind.BAD_RESPONSE, EndpointModelCatalog.FailureKind.RATE_LIMITED, EndpointModelCatalog.FailureKind.PAYMENT_REQUIRED)

    /** A server that answers with no models says so (the edit form's row). */
    val emptyServerLine: String?
        get() = if (conn == ConnState.Connected && fetchedModels.isEmpty()) ComputerSetupCopy.connectedEmpty(localKind) else null

    /** The pull-onto-the-computer row: ollama only (/api/pull), and only where the model section shows. */
    val offersServerDownload: Boolean get() = scope == Scope.FULL && conn == ConnState.Connected && isOllama

    val serverDownloadLabel: String get() = ComputerSetupCopy.DOWNLOAD_TO_COMPUTER

    /** Said under the model section while save is grey because the server lists none. With a list to pick from only TalkBack is told ([saveHint]). */
    val whySaveIsGrey: String?
        get() = if (scope == Scope.FULL && conn == ConnState.Connected && fetchedModels.isEmpty() && model.isBlank() && !hadNoModel) FirstRunScreensCopy.SAVE_NEEDS_A_MODEL else null

    /** TalkBack's, on "save" while the server lists several models and none is picked. */
    val saveHint: String?
        get() = if (scope == Scope.FULL && conn == ConnState.Connected && fetchedModels.isNotEmpty() && model.isBlank() && !hadNoModel)
            KeyAddCopy.chooseModelFirst(listOf(name.ifBlank { fullEndpointHost.orEmpty() })) else null

    /** B3: the save check's "no" to this key, until the key is edited or a check passes. */
    val showsRejectedChecklist: Boolean
        get() = keyFieldError != null && conn == ConnState.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)

    /** B1's paste chip. The screen reads the clipboard only inside the chip's tap and hands the string here. */
    fun paste(clipboard: String?) {
        val text = KeyText.trimWhitespaceAndNewlines(clipboard ?: "")
        if (text.isEmpty()) return
        take(text)
        keyFieldError = null
    }

    /** A pasted text: this place's one key out of it, or nothing, and what the field held stays. */
    private fun take(text: String) {
        if (takesAnthropics(text)) return
        when (val read = KeyEntry.read(text, keyPlace)) {
            is KeyEntry.Read.Key -> apiKey = read.key
            is KeyEntry.Read.Refused -> refuseEntry(read)
            KeyEntry.Read.Empty -> {}
        }
    }

    private fun refuseEntry(read: KeyEntry.Read.Refused) { onAnimatedChange { keyRefusal = read }; keyRejections += 1; keyShakes += 1 }
    /** Bumped when a text was not taken: the row shakes, and the focus stays where it is. */
    var keyShakes = 0; private set

    /** Whose key this form takes. A server of the user's own takes any one token. */
    private val keyPlace: KeyEntry.Place get() = KeyEntry.Place.at(fullEndpoint)

    /**
     * Before the key in the field is asked with or saved: it is this provider's one key, and nothing around it. False: neither happens.
     * [said]: a tap asked, so the refusal shows; the form's own probe says nothing of a key still being typed.
     */
    private fun settleKey(said: Boolean): Boolean {
        val typed = apiKey.trim()
        if (typed.isEmpty() || typed == storedKey && storedAt == server(fullEndpoint) && CredentialHeaders.isSendable(typed, fullEndpoint)) return true
        return when (val read = KeyEntry.read(apiKey, keyPlace)) {
            is KeyEntry.Read.Key -> { if (read.key != typed) apiKey = read.key; true }
            is KeyEntry.Read.Refused -> { if (said) refuseEntry(read); false }
            KeyEntry.Read.Empty -> true
        }
    }

    /**
     * Every edit of the key field. An Anthropic key (`sk-ant-…`, or a pasted `ANTHROPIC_API_KEY=…`) put into a custom server form that has
     * no address yet fills in Anthropic's own, as autodetect saves it. It asks nothing: "connect" does.
     */
    fun enterKey(text: String) {
        // the keyboard's own paste arrives as an edit: many letters at once are read as a paste is
        if (text.length - apiKey.length >= PASTED_AT_ONCE) return take(text)
        if (!takesAnthropics(text)) apiKey = text
    }

    private fun takesAnthropics(text: String): Boolean {
        if (form != Form.CUSTOM_SERVER || endpointHost.isNotBlank()) return false
        val key = KeyPaste.parse(text).found.singleOrNull()?.takeIf { it.verdict == KeyPaste.Found.Verdict.Server(KeyServer.anthropic) }?.key ?: return false
        apiKey = key
        endpointEdited(Provider.anthropic.endpoint)
        autofillPlaceLabel()
        return true
    }

    /** True when everything saved and the screen should dismiss; false keeps it up, and keySaveError says a refused key. */
    fun save(): Boolean {
        val s = store ?: return false
        // AddEditProviderView disables the save button on `!isValid`; the model refuses too, because a place saved
        // without a model was activated and shown on the chip as "on your own machine · 10.0.2.2" while Where listed
        // "no setups yet" (emulator, 2026-09-04) — an unusable half-record, silently.
        if (!isValid) return false
        followToOwnMachine()
        if (!settleKey(said = true)) return false
        if (missingRequiredKey) {
            keyFieldError = "enter your ${consoleDisplayName.lowercase()} api key to save this setup."
            keyFocusRequest += 1
            return false
        }
        val id = editingProviderID ?: UUID.randomUUID().toString()
        val trimmedModel = model.trim()
        val provider = Provider(
            id = id, name = name.trim(),
            // The NORMALISED base, not the raw field: saving what was typed is what made a working "connect a computer" 404 at inference time.
            endpoint = savedEndpoint,
            model = trimmedModel, authHeaderName = authHeaderName.trim().ifEmpty { null }, requiresAPIKey = requiresAPIKey,
            supportsModelBrowsing = supportsModelBrowsing, extraParams = extraParamsList.filter { it.first.isNotEmpty() }.toMap(),
            maxMessages = maxMessages, hasBuiltInGrounding = hasBuiltInGrounding, omitSystemPrompt = omitSystemPrompt,
            modelCapabilities = capabilitiesToSave(trimmedModel), apiChoice = ServerApi.raw(apiChoice.takeIf { offersApiChoice }))
        // THE KEY FIRST (2026-12-27): refused, nothing has changed and the form stays as it is. An endpoint already configured folds into that record, and the
        // key is for the address, whichever record ends up there. A stored key goes when the user emptied the field it was in, or with the address the setup left
        val before = editingProvider; val moved = before != null && ProviderAccounts.endpointKey(before.endpoint) != ProviderAccounts.endpointKey(provider.endpoint)
        val landsOn = editingProviderID ?: s.providers.firstOrNull { !it.isLocal && ProviderAccounts.endpointKey(it.endpoint) == ProviderAccounts.endpointKey(provider.endpoint) }?.id ?: id
        val emptied = apiKey.isBlank() && before != null && !moved && storedKey.isNotEmpty()
        if (apiKey.isNotBlank() || emptied) try { s.setCredential(apiKey, provider.endpoint, landsOn) } catch (_: Exception) { keySaveError = true; return false }
        val savedID = if (editingProviderID != null) { s.updateProvider(provider); id } else s.addProvider(provider)
        // with a key or without: an old one left there would be listed nowhere, and nothing could remove it
        if (moved) s.leftAddress(before)
        // Settings is another door onto the same list — but only once the key is SAVED: what it fetched is what the
        // Where row's count and the browser's first frame should show.
        if (fetchedModels.isNotEmpty()) catalogStore?.record(fetchedModels, provider, apiKey)
        // Adding activates; editing leaves the active provider unchanged unless none is set.
        if (editingProviderID == null || s.currentProviderID == null) s.currentProviderID = savedID
        return true
    }

    /** The alert after a 402 at save. A key that couldn't be checked has no alert any more: the form asks (1.2.2). */
    object KeySaveCopy {
        // Final wording (#66, the maintainer 2026-12-16; iOS): change only with his go. The alert's title after a 402 at save; the key WAS saved.
        const val NO_CREDIT_TITLE = "key saved, no credit"
        // Final wording (#66, the maintainer 2026-12-16; iOS): change only with his go. No hedge: OpenRouter's docs say a zero balance still allows free
        // models (50 a day) and a negative one blocks everything, so a 402 means messages will fail.
        const val NO_CREDIT = "this account is out of credit, so messages will fail until you add credit with the provider."
    }

    companion object {
        /** More letters than one edit types: a text put in whole. */
        private const val PASTED_AT_ONCE = 8

        /** How long the save button's checkmark stays before the screen dismisses (#65 MOTION 3; iOS dismissAfterSaved 0.6 s). */
        const val DISMISS_AFTER_SAVED_MS = 600L

        /**
         * The gateway's attestation report for [model], as the session's model leg asks it (AttestationService.attestationUrl:
         * `model`, `signing_algo=ed25519`, a fresh 32-byte nonce): refused to a wrong key, served to a request with none. Built here because providers
         * cannot reach confidential; same host and path, so no new destination.
         */
        fun nearAttestationReportURL(base: String, model: String): String {
            val nonce = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val params = buildList { if (model.isNotEmpty()) add("model=" + java.net.URLEncoder.encode(model, "UTF-8")); add("signing_algo=ed25519"); add("nonce=$nonce") }
            return base.trimEnd('/') + "/attestation/report?" + params.joinToString("&")
        }

        /** The production probe surfaces. */
        fun liveCatalog(): EndpointProbe.Catalog = EndpointProbe.Catalog(
            detectKind = { base -> when { OllamaAdapter.isOllama(base) -> LocalServerKind.OLLAMA; LMStudioAdapter.isLMStudio(base) -> LocalServerKind.LM_STUDIO; else -> LocalServerKind.UNKNOWN } },
            listOllama = { OllamaAdapter.listModels(it) },
            listLMStudio = { LMStudioAdapter.listModels(it) },
            // ROUTED BY HOST, as EndpointProbe.Catalog.live is on iOS: each cloud's own adapter, the generic probe only
            // for a host no adapter handles. This dropped the host and probed everything generically, so settings
            // listed near.ai, Grok, Fireworks, OpenRouter and NVIDIA as bare ids — no prices, non-chat models
            // included (OpenRouter: 450 rows where the browser, through the adapter, has 379). Now that the probe's
            // list is also saved to the store, the generic list would have become the Where row's count.
            liveCatalog = { host, base, key, header -> ModelCatalog.liveCatalog(EndpointModelCatalog.Source.resolve(host), base, key, header) },
            loadedOllama = { OllamaAdapter.loadedModels(it) },
            loadedLMStudio = { LMStudioAdapter.loadedModels(it) },
            validateKey = { key, endpoint -> ProviderKeyValidator.validate(key, endpoint) },
        )
    }
}
