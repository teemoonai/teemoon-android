// ports: teemoon/Providers/AddKeysModel.swift @ iOS port pending (1.3)
package ai.teemoon.providers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The answer to "which provider is this for?" and to the questions after it. */
sealed interface KeyChoice {
    data class Service(val service: KeyService) : KeyChoice
    /** Another openai-compatible server: it needs an address, so the custom form takes it. */
    data object OtherCompatible : KeyChoice
    /** One of a two-region provider's addresses. */
    data class Region(val address: KeyServer.Address) : KeyChoice
    /** Yes to the provider the pasted words name ([KeyPaste.Found.hint]). */
    data object Hinted : KeyChoice
    /** Brave's one key for its search and its answers: saved in both places (the maintainer's call, 2026-12-22). */
    data object BothBrave : KeyChoice
}

/**
 * "add several keys" (#65 D1/D2): the found rows of one paste, each checked only with its own provider by the shipped
 * save check ([SaveKeyProbe]), a replace ask for a provider that already has a key, and one save.
 * Never keep the pasted text: [paste] parses and drops it (the #65 spec: "the raw pasted text lives only in memory for
 * the parse … nothing logged"). Never try one key against several providers.
 *
 * Plain state, no Android imports: the screen bumps a version on [onChange], as AddEditProviderScreen does.
 */
class AddKeysModel(
    /** The save check's surfaces; tests hand a fake, production the form's live catalog. */
    private val catalog: EndpointProbe.Catalog = AddEditProviderModel.liveCatalog(),
) {
    enum class NotChecked {
        /** NVIDIA's /models answers 200 to any key. */
        NVIDIA,
        /** Its only check is a paid search. */
        BRAVE_ANSWERS,
        /** The web-search key is saved untested, as its own screen saves it. */
        WEB_SEARCH,
    }

    sealed interface Check {
        data object Idle : Check
        data object Checking : Check
        data object Works : Check
        data object Rejected : Check
        /**
         * Android: a 402 is a real key with no credit (#66). iOS reads it as `works`; Android's key form saves it with
         * the out-of-credit warning (AddEditProviderModel.KeySaveCopy.NO_CREDIT), so this row says the same and saves.
         */
        data object NoCredit : Check
        data object CouldNotCheck : Check
        data class NotCheckedFor(val why: NotChecked) : Check
        data object AlreadySaved : Check
        data object Mismatch : Check
        data object Unknown : Check
        /** Answered "another openai-compatible server": it needs an address, so the custom form takes it. */
        data object NotHere : Check
        /** [Row.question] is open. */
        data object WaitingForAnswer : Check
    }

    /** What a key's own server said when it was asked: its API, the header the key was taken in, and the model a setup starts with. */
    data class Learned(val api: Provider.WireFormat? = null, val authHeaderName: String? = null, val model: String? = null, val list: List<KnownModel>? = null)

    /** One place that takes one key, however its address is spelled. [setup] is what is saved there; null for the web-search key. */
    data class Place(val id: String, val name: String, val setup: Provider?)

    data class Row(
        val id: Int,
        val found: KeyPaste.Found,
        val answer: KeyChoice? = null,
        val check: Check = Check.Idle,
        /** D2: null = not answered (the saved key stays), true = replace, false = keep. Read through [replaceAnswer]: it holds only for the question it was given to. */
        val replace: Boolean? = null,
        val answeredQuestion: String? = null,
        /** The save tap has asked this row's pasted address about its key. */
        val askedPasted: Boolean = false,
        /** The user's own yes to a key that looks like another provider's than the pasted address ([needsTurningOn]). */
        val turnedOn: Boolean = false,
        val learned: Learned? = null,
        /** Its provider's models, read once with this key after the check took it ([readLists]); null until then, empty when there is no list to read. */
        val list: List<KnownModel>? = null,
        /** The model picked from [list] ([AddKeysModel.chooseModel]). */
        val chosen: KnownModel? = null,
    ) {
        val ending: String get() = KeyMask.ending(found.key)

        /**
         * The provider this key's own start says it is from, when the pasted address is some other host: the row names it, so the person sees
         * whose key the text sends elsewhere before the save tap (security review, 2026-12-23). Null when the start says nothing.
         */
        val keyOfAnotherProvider: String?
            get() {
                val host = Provider.parsedHost((found.verdict as? KeyPaste.Found.Verdict.Pasted)?.to?.base) ?: return null
                return when (val g = KeyPrefix.guess(found.key)) {
                    is KeyPrefix.Guess.Service -> g.service.displayName.takeIf { g.service.host != host }
                    is KeyPrefix.Guess.Server -> g.server.label.takeIf { g.server.addresses.none { it.host == host } }
                    else -> null
                }
            }

        /** What the screen says of a row that [check] alone doesn't: read this first. */
        sealed interface Notice {
            /** Named, never saved. [check] is Unknown. */
            data class NotAChatKey(val never: NeverChatKey) : Notice
            /** The address can't be used. [check] is Unknown; never saved. */
            data class BadAddress(val problem: PastedAddress.Problem) : Notice
            /** The address came from the paste: the title is its host. [waiting] until the save tap checks the key there ([check] is then CouldNotCheck, which saves). */
            data class FromPaste(val waiting: Boolean) : Notice
            /** Google refused a key of its newer AQ. format at this address. [check] is Rejected. */
            data object NewGoogleKeyRefused : Notice
        }

        val notice: Notice?
            get() = when (val v = found.verdict) {
                is KeyPaste.Found.Verdict.NotAChatKey -> Notice.NotAChatKey(v.never)
                is KeyPaste.Found.Verdict.BadAddress -> Notice.BadAddress(v.problem)
                is KeyPaste.Found.Verdict.Pasted -> Notice.FromPaste(waiting = !askedPasted && check != Check.AlreadySaved)
                is KeyPaste.Found.Verdict.Server -> Notice.NewGoogleKeyRefused.takeIf { check == Check.Rejected && found.key.startsWith("AQ.") }
                else -> null
            }

        sealed interface Question {
            /** Which service. With a hint, that provider is the first answer and preselected. */
            data class Service(val hint: KeyHint?) : Question
            data object Brave : Question
            /** Which of the provider's two addresses. [picked] is preselected; [said]: the text itself names that region ([KeyPaste.Found.regionSaid]). */
            data class Region(val server: KeyServer, val picked: KeyServer.Address?, val said: Boolean = false) : Question
        }

        /** The question this row still asks, or null. Nothing is sent before it is answered. */
        val question: Question?
            get() = if (check != Check.WaitingForAnswer) null else when (val v = found.verdict) {
                KeyPaste.Found.Verdict.AskBrave -> Question.Brave
                is KeyPaste.Found.Verdict.AskRegion -> Question.Region(v.server, found.region, found.regionSaid)
                KeyPaste.Found.Verdict.AskSK, KeyPaste.Found.Verdict.Unknown ->
                    found.hint?.regions?.takeIf { answer == KeyChoice.Hinted }?.let { Question.Region(it, found.region, found.regionSaid) } ?: Question.Service(found.hint)
                else -> null
            }

        /** The open question's answers in the order to show them. */
        val choices: List<KeyChoice>
            get() = when (val q = question) {
                is Question.Service -> {
                    val nearAI = KeyHint.Service(KeyService.NEAR_AI)
                    buildList {
                        if (q.hint != null && q.hint != nearAI) add(KeyChoice.Hinted)
                        // near.ai's keys all start sk-, so it is no answer for another.
                        if (found.verdict == KeyPaste.Found.Verdict.AskSK) add(KeyChoice.Service(KeyService.NEAR_AI))
                        else if (q.hint == nearAI) add(KeyChoice.Hinted)
                        add(KeyChoice.OtherCompatible)
                    }
                }
                Question.Brave -> listOf(KeyChoice.Service(KeyService.BRAVE_SEARCH), KeyChoice.Service(KeyService.BRAVE_ANSWERS), KeyChoice.BothBrave)
                is Question.Region -> q.server.addresses.map { KeyChoice.Region(it) }
                null -> emptyList()
            }

        /** The answer to show as suggested before the user confirms it. Never act on it. */
        val preselected: KeyChoice?
            get() = when (val q = question) {
                is Question.Service -> when {
                    q.hint == null -> null
                    KeyChoice.Hinted in choices -> KeyChoice.Hinted
                    else -> KeyChoice.Service(KeyService.NEAR_AI).takeIf { q.hint == KeyHint.Service(KeyService.NEAR_AI) }
                }
                is Question.Region -> q.picked?.let { KeyChoice.Region(it) }
                else -> null
            }

        /** The service this row's key goes to, once known; null for a key saved in both of Brave's places ([places]). */
        val service: KeyService? get() = services.singleOrNull()

        private val services: List<KeyService>
            get() = when (val v = found.verdict) {
                is KeyPaste.Found.Verdict.Service -> listOf(v.service)
                KeyPaste.Found.Verdict.AskBrave, KeyPaste.Found.Verdict.AskSK, KeyPaste.Found.Verdict.Unknown -> when (answer) {
                    is KeyChoice.Service -> listOf(answer.service)
                    KeyChoice.Hinted -> listOfNotNull((found.hint as? KeyHint.Service)?.service)
                    KeyChoice.BothBrave -> listOf(KeyService.BRAVE_SEARCH, KeyService.BRAVE_ANSWERS)
                    else -> emptyList()
                }
                else -> emptyList()
            }

        /** Where a key with no preset goes, once known. */
        val destination: KeyDestination?
            get() {
                fun picked(s: KeyServer) = (answer as? KeyChoice.Region)?.address?.takeIf { it in s.addresses }?.let(s::destination)
                return when (val v = found.verdict) {
                    is KeyPaste.Found.Verdict.Server -> v.server.destination(v.server.addresses[0])
                    is KeyPaste.Found.Verdict.AskRegion -> picked(v.server)
                    is KeyPaste.Found.Verdict.Pasted -> v.to
                    KeyPaste.Found.Verdict.AskSK, KeyPaste.Found.Verdict.Unknown -> (found.hint as? KeyHint.Server)?.server?.let { s ->
                        if (answer == KeyChoice.Hinted && !s.asksRegion) s.destination(s.addresses[0]) else picked(s)
                    }
                    else -> null
                }
            }

        /** Everywhere this key is to be saved, once known: one place, or Brave's two. */
        val places: List<Place>
            get() = destination?.let { to ->
                val setup = to.provider(learned?.api, learned?.authHeaderName)
                listOf(Place(Provider.presetMatchKey(setup.endpoint), to.name, setup))
            } ?: services.map { s -> Place(s.preset?.presetMatchKey ?: s.word, if (s == KeyService.BRAVE_SEARCH) KeyAddCopy.BRAVE_WEB_SEARCH_NAME else s.displayName, s.preset) }

        /** The name of the place the key goes to: "openrouter", "mistral", a pasted host. */
        val placeName: String? get() = places.takeIf { it.isNotEmpty() }?.joinToString(" and ") { it.name }

        /**
         * What the row is called: its place, the provider it asks about, the variable it came under, or that it wasn't recognised. Never
         * blank, and never a name out of the text for a row whose address came from it ([KeyDestination.name]).
         */
        val title: String
            get() = placeName ?: when (val v = found.verdict) {
                KeyPaste.Found.Verdict.AskBrave -> KeyAddCopy.A_BRAVE_KEY
                is KeyPaste.Found.Verdict.AskRegion -> v.server.label
                is KeyPaste.Found.Verdict.NotAChatKey -> v.never.label
                is KeyPaste.Found.Verdict.BadAddress -> (v.problem as? PastedAddress.Problem.NotHttps)?.host ?: KeyAddCopy.AN_UNRECOGNISED_KEY
                KeyPaste.Found.Verdict.AskSK -> (question as? Question.Region)?.server?.label ?: KeyAddCopy.AN_SK_KEY
                else -> (question as? Question.Region)?.server?.label
                    ?: found.name?.lowercase()?.takeIf { n -> n.any { it.isLetterOrDigit() } } ?: KeyAddCopy.AN_UNRECOGNISED_KEY
            }

        override fun toString() = "Row($id, $found, $check)"
    }

    /** What the store gives this screen: the saved key per endpoint, and a preset connected with a key. */
    interface Store {
        fun credential(endpoint: String): String?
        /** The setup already saved at this address: a key pasted for it is asked about in its own header. */
        fun setup(endpoint: String): Provider? = null
        /** Adds (or folds into) the setup at this address and stores the key. Throws on a Keystore failure. */
        fun connect(preset: Provider, apiKey: String)
        /** The same, saying whether [preset]'s model was picked on the page: only a pick moves a setup that is already there to another model. */
        fun connect(preset: Provider, apiKey: String, pickedModel: Boolean) = connect(preset, apiKey)
        /** The list this key's provider answered on the page, once its setup is saved: its models keep the names they had there, and it isn't asked again. */
        fun listed(models: List<KnownModel>, at: Provider, apiKey: String) {}
    }

    var store: Store? = null
    /** The saved web-search key ("" when none) and its save; wired to the app settings by the screen. */
    var webSearchKey: () -> String = { "" }
    var saveWebSearchKey: (String) -> Unit = {}
    var onChange: () -> Unit = {}

    var rows: List<Row> = emptyList(); private set
    var ignoredLines = 0; private set
    /** Found keys past [MAX_ROWS]: no row, never checked. */
    var notTaken = 0; private set
    /** For a place with more than one row, the row to save. */
    var picked: Map<String, Int> = emptyMap(); private set
    /** Bumped once per paste when every check it started has finished: the step's one success. */
    var checksFinished = 0; private set
    /** Bumped once per batch of checks that held a rejection: one error signal, never one per key. */
    var rejections = 0; private set

    /** Bumped by every paste so a check that lands after a new paste is dropped. */
    private var generation = 0
    private var finishedGeneration = -1

    /** True while the save tap asks the pasted addresses about their keys. */
    var saving = false; private set
    /** Bumped by every [stopChecks]: a check or a save tap belongs to the visit it was made in. */
    private var stops = 0
    /** Checks out now. They hold keys, so leaving or another paste cancels them. */
    private val inFlight = LinkedHashSet<Job>()
    /** Rows whose list is being read. */
    private val listing = HashSet<Int>()
    /** On its way out ([leave]): what a paste brings now is dropped. */
    var left = false; private set
    /** Bumped when a page that was on its way out is shown again: the checks it stopped are to be started. */
    var returns = 0; private set

    /**
     * The page is on its way out: back, or its sheet let go. It is still drawn while it slides away, and a save tap whose check answers
     * then saves nothing ([AddEditProviderModel.leave] is the forms' own). A check that is out is cut off, and one that has not started is
     * not made; shown again ([returns]), both are made afresh.
     */
    fun leave() { if (!left) { left = true; stopChecks(); onChange() } }
    fun returned() { if (left) { left = false; returns += 1; onChange() } }

    /**
     * Never leave a check running for rows that are gone, or a row "checking" that nothing checks: its key would go on to the next address
     * of its check, and the page could never save. A check cut off is as before it was asked; a pasted address waits for the next save tap.
     */
    private fun stopChecks() {
        stops += 1
        listing.clear()   // a request slow to stop must not keep the next visit from reading its list
        inFlight.toList().forEach { it.cancel() }
        rows = rows.map { if (it.check != Check.Checking) it else if (it.destination?.fromPaste == true) it.copy(askedPasted = false, check = Check.CouldNotCheck) else it.copy(check = Check.Idle) }
    }

    // Paste

    /** The rows of an already-parsed paste (the screen parses once, for its redacted drawing). */
    fun apply(result: KeyPaste.Result) {
        stopChecks(); generation += 1
        ignoredLines = result.ignoredLines
        picked = emptyMap()
        notTaken = (result.found.size - MAX_ROWS).coerceAtLeast(0)
        rows = result.found.take(MAX_ROWS).mapIndexed { i, found -> Row(i, found).let { it.copy(check = initialCheck(it)) } }
        onChange()
    }

    fun clear() {
        stopChecks(); generation += 1
        rows = emptyList(); ignoredLines = 0; notTaken = 0; picked = emptyMap()
        onChange()
    }

    val ignoredLine: String? get() = if (ignoredLines > 0) KeyAddCopy.ignoredLines(ignoredLines) else null
    val notTakenLine: String? get() = if (notTaken > 0) KeyAddCopy.tooManyKeys(rows.size) else null

    // Checks

    /** Checks every row still idle, a few at a time, each with its own provider only. */
    suspend fun checkAll() {
        val ids = rows.filter { it.check == Check.Idle }.map { it.id }
        val asked = generation
        check(ids)
        try { finishChecks(asked) } finally { readLists() }
    }

    private fun finishChecks(asked: Int) {
        if (asked != generation || finishedGeneration == generation || rows.isEmpty() ||
            rows.any { it.check == Check.Idle || it.check == Check.Checking }) return
        finishedGeneration = generation
        checksFinished += 1
        onChange()
    }

    /** Takes only an answer the row's open question offers: any other would send a key where nobody chose, and a second tap would send it twice. */
    suspend fun answer(id: Int, choice: KeyChoice) {
        if (left) return
        val i = rows.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        if (choice !in rows[i].choices) return
        val answered = rows[i].copy(answer = choice, replace = null, answeredQuestion = null, learned = null, list = null, chosen = null)
        update(i) { answered.copy(check = initialCheck(answered)) }
        check(listOf(id))
        readLists()
    }

    private fun initialCheck(row: Row): Check {
        when (row.found.verdict) {
            is KeyPaste.Found.Verdict.Mismatch -> return Check.Mismatch
            is KeyPaste.Found.Verdict.BadAddress, is KeyPaste.Found.Verdict.NotAChatKey -> return Check.Unknown
            KeyPaste.Found.Verdict.Unknown -> if (row.found.hint == null) return Check.Unknown
            else -> {}
        }
        if (row.answer == KeyChoice.OtherCompatible) return Check.NotHere
        val places = row.places.ifEmpty { return Check.WaitingForAnswer }
        if (places.all { existingKey(it) == row.found.key }) return Check.AlreadySaved
        // Never Idle: the paste's own checks must not reach an address the text chose.
        if (row.destination?.fromPaste == true) return Check.CouldNotCheck
        if (row.destination != null) return Check.Idle
        return when (row.service) {
            KeyService.NVIDIA -> Check.NotCheckedFor(NotChecked.NVIDIA)
            // null: a brave key saved in both its places, where only the answers side has a check at all
            KeyService.BRAVE_ANSWERS, null -> Check.NotCheckedFor(NotChecked.BRAVE_ANSWERS)
            KeyService.BRAVE_SEARCH -> Check.NotCheckedFor(NotChecked.WEB_SEARCH)
            KeyService.NEAR_AI, KeyService.OPEN_ROUTER, KeyService.GROK, KeyService.FIREWORKS -> Check.Idle
        }
    }

    private fun update(i: Int, f: (Row) -> Row) {
        rows = rows.toMutableList().also { it[i] = f(it[i]) }
        onChange()
    }

    private suspend fun check(ids: List<Int>) {
        val visit = stops
        val requests = ArrayDeque<Row>()
        for (id in ids) {
            val i = rows.indexOfFirst { it.id == id }
            if (i < 0 || rows[i].check != Check.Idle) continue
            requests += rows[i]
            update(i) { it.copy(check = Check.Checking) }
        }
        if (requests.isEmpty()) return
        var sawRejection = false
        // a few at a time, and none started once another paste landed or the page was left: those keys are then never sent
        coroutineScope { val all = launch { repeat(minOf(MAX_CHECKS_AT_ONCE, requests.size)) { launch { while (stops == visit) {
            val row = requests.removeFirstOrNull() ?: break
            val answer = ask(row)
            val i = rows.indexOfFirst { it.id == row.id }
            if (stops != visit || i < 0 || rows[i].check != Check.Checking) continue
            val next = when (answer.first) {
                AddEditProviderModel.SaveKeyCheck.ACCEPTED -> Check.Works
                AddEditProviderModel.SaveKeyCheck.REJECTED -> { sawRejection = true; Check.Rejected }
                AddEditProviderModel.SaveKeyCheck.NO_CREDIT -> Check.NoCredit
                AddEditProviderModel.SaveKeyCheck.UNCHECKED -> Check.CouldNotCheck
            }
            update(i) { it.copy(check = next, learned = answer.second, list = answer.second?.list ?: it.list) }
        } } } }
            inFlight += all
            try { all.join() } finally { inFlight -= all }
        }
        if (sawRejection) { rejections += 1; onChange() }
    }

    /** [setup] in the header its saved setup sends the key in: a new key changes nothing else there ([ProviderHealing.rekeyed]). */
    private fun asSaved(setup: Provider): Provider = saved(setup)?.authHeaderName?.trim()?.ifEmpty { null }?.let { setup.copy(authHeaderName = it) } ?: setup

    /** One key, asked of its own place only: the app's own setups by their shipped check, every other server by [askServer]. */
    private suspend fun ask(row: Row): Pair<AddEditProviderModel.SaveKeyCheck, Learned?> {
        val setup = row.places.singleOrNull()?.setup ?: return AddEditProviderModel.SaveKeyCheck.UNCHECKED to null
        val key = row.found.key
        // all of a server's answer to one key, its second asks included: the page saves nothing while a row is checking
        if (row.destination != null && Provider.known.none { it.id == setup.id }) return withTimeoutOrNull(BoundedAnswer.DEADLINE_MS) { askServer(row.destination!!, key) }
            ?: (AddEditProviderModel.SaveKeyCheck.UNCHECKED to null)
        // an address out of the paste can be a preset's whose check proves nothing (NVIDIA) or costs a search (Brave Answers)
        if (!SaveKeyProbe.checkable(setup.endpoint) || SaveKeyProbe.base(setup.endpoint) == null) return AddEditProviderModel.SaveKeyCheck.UNCHECKED to null
        val verdict = SaveKeyProbe.check(asSaved(setup), key, catalog)
        return verdict to startingModel(setup, key, verdict)
    }

    /**
     * A server with no compiled setup, asked for its models with the key the way its sends will carry it ([ServerApi.ask]: that address
     * only, no redirect followed). The list names the model the setup starts with, so nothing more is asked for one.
     *
     * Some of these list their models for anyone, and a list open to anyone says yes to any key. So a yes counts only when the same
     * list, asked again with no key, is refused ([ServerApi.refusesWithNoKey]); any other answer, no answer included, leaves the key "couldn't check". (Where the
     * key was refused as Bearer and only an open list answered the second header, [ServerApi.ask] already lets the refusal stand.)
     */
    private suspend fun askServer(to: KeyDestination, key: String): Pair<AddEditProviderModel.SaveKeyCheck, Learned?> {
        if (Provider.isNearAIHost(Provider.parsedHost(to.base))) return askNear(to, key)
        val unchecked = AddEditProviderModel.SaveKeyCheck.UNCHECKED
        // a pasted address that is a server already set up by hand is asked as that setup sends: in its own header. A table's entry as the table says
        val header = if (to.fromPaste) store?.setup(to.endpoint())?.authHeaderName?.trim()?.ifEmpty { null } else null
        val answer = try { catalog.askServer(to.base, key, to.api, header) } catch (e: CancellationException) { throw e } catch (_: Exception) { return unchecked to null }
        val verdict = ServerApi.verdict(answer)
        val listed = answer.list as? EndpointModelCatalog.ProbeResult.Connected ?: return verdict to null
        val keyless = try { catalog.askServer(to.base, "", answer.api ?: to.api, answer.authHeaderName).list } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        val learned = Learned(answer.api, answer.authHeaderName, unasked(to.provider(answer.api), listed.models), listed.models)
        if (ServerApi.refusesWithNoKey(keyless)) return verdict to learned
        // the list is open, or nobody knows: the key is tried where the setup's messages will go, as the custom server form tries it. A wrong one is refused there
        val said = if (!SaveKeyProbe.checksWire(Provider.parsedHost(to.base))) unchecked
            else SaveKeyProbe.wireKeyCheck(to.base, answer.api ?: to.api ?: Provider.WireFormat.OPENAI_CHAT, key, answer.authHeaderName, catalog, listed = unchecked)
        return said to learned
    }

    /**
     * near.ai at an address of its own that is not the preset's (its Messages path, another host): the key goes only where near.ai's own check
     * takes it, to a gateway this app verified ([NearKeyWire]), and never to that address's list, which is open and is asked without it.
     */
    private suspend fun askNear(to: KeyDestination, key: String): Pair<AddEditProviderModel.SaveKeyCheck, Learned?> {
        val answer = try { catalog.askServer(to.base, "", to.api, null) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        val models = (answer?.list as? EndpointModelCatalog.ProbeResult.Connected)?.models
        val model = models?.firstOrNull()?.id?.takeIf { it.isNotBlank() }
        val api = to.api ?: answer?.api
        // the chat check is one model's report: with no model there is nothing to ask
        if (model == null && api != Provider.WireFormat.ANTHROPIC_MESSAGES) return AddEditProviderModel.SaveKeyCheck.UNCHECKED to null
        return SaveKeyProbe.check(to.base, to.endpoint(api), model.orEmpty(), key, null, catalog) to Learned(api, null, models?.let { unasked(to.provider(api), it) }, models)
    }

    /**
     * The model a setup of the app's own with no compiled one starts with (Anthropic's address, [Provider.anthropic]): the first of its
     * key's own list, by its [ModelDefaultRule]. Its key form used to fetch it; since Anthropic is in no list (the maintainer's call,
     * 2026-12-22) this is the only door that saves it without a form, and it saved a setup with no model: at first run the save ended in
     * a chat whose place had nothing to send to. Asked only for a key the check accepted (a 402 is this same list's answer already), of the key's own address, as its sends ask
     * ([ServerApi.ask]: x-api-key, no redirect): the URL the check itself asked, so no new destination. Never for a key that replaces
     * a saved one: that setup keeps the model it was running ([ProviderHealing.addProvider]), so its key brings none. With no list
     * (offline, an empty one) the setup is saved as before, and its row in the where sheet picks the model.
     */
    private suspend fun startingModel(setup: Provider, key: String, verdict: AddEditProviderModel.SaveKeyCheck): Learned? {
        if (setup.model.isNotEmpty() || verdict != AddEditProviderModel.SaveKeyCheck.ACCEPTED) return null
        if (!store?.credential(setup.endpoint).isNullOrEmpty()) return null
        val base = SaveKeyProbe.base(setup.endpoint) ?: return null
        val listed = try { catalog.askServer(base, key, setup.wireFormat, setup.authHeaderName).list }
            catch (e: CancellationException) { throw e } catch (_: Exception) { return null }
        val models = (listed as? EndpointModelCatalog.ProbeResult.Connected)?.models.orEmpty()
        return Learned(model = unasked(setup, models), list = models)
    }

    // The model a setup starts with

    /** What a found row shows of the model its setup starts with: a setup to browse as, the model's id and its name. */
    data class StartingModel(val setup: Provider, val id: String, val name: String) {
        /** None yet, and teemoon doesn't guess: the user picks one, and save waits for it. */
        val needsPick: Boolean get() = id.isEmpty()
    }

    /** The model a setup takes with nobody asked: its provider's rule, or the only one there is. Never the first of several (the maintainer, 2026-12-26). */
    private fun unasked(setup: Provider, models: List<KnownModel>): String? =
        (setup.defaultModelRule?.resolve(models) ?: models.singleOrNull()?.id)?.takeIf { it.isNotBlank() }

    /** The one setup [row]'s key is to be saved as, when it has models to choose from. */
    private fun modelSetup(row: Row): Provider? =
        // a key that couldn't be checked can still have brought its list (google answers a request with no key 404)
        if (row.check != Check.Works && row.check != Check.NoCredit && row.check != Check.NotCheckedFor(NotChecked.NVIDIA) && !(row.check == Check.CouldNotCheck && !row.list.isNullOrEmpty())) null
        else targets(row).singleOrNull()?.setup?.takeUnless { it.isFixedAnswerService }

    /** What is saved at this setup's place already, whatever its key. */
    private fun saved(setup: Provider): Provider? = store?.setup(setup.endpoint)

    private fun listIsPublic(setup: Provider): Boolean = LiveCatalogStore.listIsPublic(EndpointModelCatalog.Source.resolve(Provider.parsedHost(setup.endpoint)))

    /**
     * Reads each row's list that has none, for a key its check took and that is to be saved: its own provider's, as its model browser
     * reads it, once. What a check already read is not asked again. A list open to anyone ([LiveCatalogStore.listIsPublic]) is asked
     * with no key, and one that needs the key is not asked with a key the check found out of credit. A list that can't be read is no list: the row shows no model and saves as it did.
     */
    suspend fun readLists() {
        val visit = stops
        val wanted = ArrayDeque(rows.filter { it.list == null && it.id !in listing && modelSetup(it)?.let { s -> it.check != Check.NoCredit || listIsPublic(s) } == true }.map { it.id })
        if (wanted.isEmpty() || left) return
        val mine = wanted.toSet(); listing += mine
        try { coroutineScope {
            val all = launch { repeat(minOf(MAX_CHECKS_AT_ONCE, wanted.size)) { launch { while (stops == visit) {
                val id = wanted.removeFirstOrNull() ?: break
                val row = rows.firstOrNull { it.id == id } ?: continue
                val setup = modelSetup(row) ?: continue
                val base = SaveKeyProbe.base(setup.endpoint) ?: continue
                val key = if (listIsPublic(setup)) "" else row.found.key
                val answer = try { catalog.liveCatalog(Provider.parsedHost(setup.endpoint), base, key, asSaved(setup).authHeaderName) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                val i = rows.indexOfFirst { it.id == id && it.found.key == row.found.key && it.answer == row.answer }
                if (stops == visit && i >= 0) update(i) { it.copy(list = (answer as? EndpointModelCatalog.ProbeResult.Connected)?.models.orEmpty()) }
            } } } }
            inFlight += all
            try { all.join() } finally { inFlight -= all }
        } } finally { if (stops == visit) listing -= mine }   // else already dropped, and a row in it now is a later visit's
    }

    /** The model id [setup] starts with, for the row that shows it and for the save alike: picked, else the saved setup's, what its provider's rule takes from the list or the list's only one ([unasked]), the preset's own before a list is read; null: the user picks. */
    private fun startingID(row: Row, setup: Provider): String? =
        row.chosen?.id ?: saved(setup)?.model?.ifBlank { null } ?: row.list?.takeIf { it.isNotEmpty() }?.let { unasked(setup, it) } ?: setup.model.ifBlank { null } ?: row.learned?.model

    /**
     * The model [row]'s setup starts with, or null for no row: nothing to save, or no list. A place already set up keeps its own; the app's own
     * start on their default or by their rule; of any other the user picks ([StartingModel.needsPick]), unless its list has only one.
     */
    fun startingModel(row: Row): StartingModel? {
        val list = row.list?.takeIf { it.isNotEmpty() } ?: return null
        val setup = modelSetup(row) ?: return null
        val id = startingID(row, setup) ?: return StartingModel(setup, "", KeyAddCopy.CHOOSE_A_MODEL)
        val named = row.chosen ?: list.firstOrNull { it.id == id }
        return StartingModel(setup.withModel(id), id, named?.displayName?.trim()?.ifEmpty { null }?.lowercase() ?: WhereProviderPresentation.plainName(id) ?: id)
    }

    /** [row]'s provider's list, already read: opening it asks nothing. A model's card asks who serves it with no key: this one is not saved yet, and that answer is open. */
    fun modelDoor(row: Row): ModelBrowserDoor? {
        val shown = startingModel(row) ?: return null
        val tiers = WhereProviderPresentation.showsConfidentialityTags(shown.setup)
        return ModelBrowserDoor(title = ModelListTitle.name(modelSetup(row)?.let(::saved) ?: shown.setup), models = row.list.orEmpty(), showsConfidentialityTags = tiers, allowsCustomID = !tiers,
            offersLoader = WhereProviderPresentation.offersLoader(shown.setup, "", fetch = EndpointModelCatalog::liveFetch))
    }

    /**
     * The keys that will be saved and still wait for the user to pick their model, by their places' names. Never one whose list can't be read:
     * that key saves without a model, and the first send asks for one.
     */
    val withoutAModel: List<String> get() = rowsToSave.filter { startingModel(it)?.needsPick == true }.map { it.title }

    /** Why save is off, in words; null while a check runs, or when no model is missing. */
    val chooseModelLine: String?
        get() = withoutAModel.takeIf { names -> names.isNotEmpty() && rows.none { it.check == Check.Checking || it.check == Check.Idle } }?.let(KeyAddCopy::chooseModelFirst)

    /** One with no model whose list is on its way: it may bring the model, or the question. */
    private fun awaitsList(row: Row): Boolean = row.id in listing && row.list == null && modelSetup(row)?.let { startingID(row, it) } == null

    fun chooseModel(id: Int, model: KnownModel) {
        val i = rows.indexOfFirst { it.id == id }
        if (left || i < 0 || startingModel(rows[i]) == null) return
        update(i) { it.copy(chosen = model) }
    }

    /** The save tap's first step: checks each key it is about to save at a pasted address, there only. */
    private suspend fun checkPasted() {
        val ids = rowsToSave.filter { it.destination?.fromPaste == true && !it.askedPasted }.map { it.id }
        rows = rows.map { if (it.id in ids) it.copy(askedPasted = true, check = Check.Idle) else it }
        check(ids)
    }

    // TalkBack

    /** The whole result in one sentence: "found 4 keys: openrouter, grok, brave web search, nvidia. ignored 1 other line." */
    val announcement: String
        get() {
            val names = rows.map { row ->
                when (row.found.verdict) {
                    is KeyPaste.Found.Verdict.Mismatch, is KeyPaste.Found.Verdict.BadAddress -> KeyAddCopy.AN_UNRECOGNISED_KEY
                    KeyPaste.Found.Verdict.Unknown -> row.placeName ?: KeyAddCopy.AN_UNRECOGNISED_KEY
                    else -> row.title
                }
            }
            var sentence = KeyAddCopy.foundKeys(names)
            if (ignoredLines > 0) sentence += " " + KeyAddCopy.ignoredLines(ignoredLines) + "."
            return sentence
        }

    // Pick and replace

    /** The places this row's key is not saved in yet. */
    private fun open(row: Row): List<Place> = row.places.filter { existingKey(it) != row.found.key }

    /** Another row's key wants the same place. */
    private fun contested(place: Place): Boolean = wanting(place).size > 1

    /**
     * The text sends this key to an address that is not its own provider's: it is left out of the save, and asked nowhere, until the user turns the row
     * on (2026-12-27). Its warning says why.
     */
    fun needsTurningOn(row: Row): Boolean = savable(row.check) && row.keyOfAnotherProvider != null

    private fun isLeftOut(row: Row): Boolean = !row.turnedOn && row.keyOfAnotherProvider != null

    /** The rows whose key goes to this place. */
    private fun wanting(place: Place): List<Int> = rows.filter { r -> savable(r.check) && !isLeftOut(r) && open(r).any { it.id == place.id } }.map { it.id }

    /** Several rows want this place and none of them is picked yet. */
    private fun waitsForPick(place: Place): Boolean = wanting(place).let { it.size > 1 && picked[place.id] !in it }

    /** The line over the choice: each place that takes one key, by name, never the row's other place; null when none is in question. */
    fun pickLine(row: Row): String? = open(row).filter(::contested).joinToString("\n") { KeyAddCopy.pickOne(it.name) }.ifEmpty { null }

    /** Two different keys for one place: the user picks the one to save. */
    fun needsPick(row: Row): Boolean = savable(row.check) && !isLeftOut(row) && open(row).any(::contested)

    /** The row's own button: which of several keys, and on or off for one that needs turning on. */
    fun pick(id: Int) {
        val i = rows.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        if (needsTurningOn(rows[i])) { val on = !isPicked(rows[i]); update(i) { it.copy(turnedOn = on) } }
        val row = rows[i]
        if (isLeftOut(row)) return
        picked = picked + open(row).filter(::contested).map { it.id to id }
        onChange()
    }

    fun isPicked(row: Row): Boolean = !isLeftOut(row) && open(row).filter(::contested).let { all -> (all.isNotEmpty() || needsTurningOn(row)) && all.all { picked[it.id] == row.id } }

    /** D2's question, one line for each place that already has another key; null when none has. */
    fun replaceQuestion(row: Row): String? =
        if (row.check == Check.AlreadySaved) null
        else open(row).mapNotNull { p -> existingKey(p)?.takeIf { it.isNotEmpty() }?.let { KeyAddCopy.replace(p.name, old = KeyMask.ending(it), new = row.ending) } }
            .joinToString("\n").ifEmpty { null }

    fun decideReplace(id: Int, replace: Boolean) {
        val i = rows.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        update(i) { it.copy(replace = replace, answeredQuestion = replaceQuestion(it)) }
    }

    /** The answer to [replaceQuestion] as it stands. Another line in it, or one less, is another question: a yes to one saved key is never a yes to one that came later. */
    fun replaceAnswer(row: Row): Boolean? = row.replace.takeIf { row.answeredQuestion == replaceQuestion(row) }

    // Save

    private fun savable(check: Check): Boolean = when (check) {
        Check.Works, Check.NoCredit, Check.CouldNotCheck, is Check.NotCheckedFor -> true
        else -> false
    }

    /** Where this row's key would be written now: not where another row was picked, nor over a saved key nobody said to replace. Nowhere
     * while one of its places waits for a pick: the page would save the rest and close over the open question. */
    private fun targets(row: Row): List<Place> =
        if (!savable(row.check) || isLeftOut(row) || open(row).any(::waitsForPick)) emptyList()
        else open(row).filter { p -> (!contested(p) || picked[p.id] == row.id) && (existingKey(p).isNullOrEmpty() || replaceAnswer(row) == true) }

    val rowsToSave: List<Row> get() = rows.filter { targets(it).isNotEmpty() }

    val saveCount: Int get() = rowsToSave.size

    val canSave: Boolean get() = !saving && saveCount > 0 && withoutAModel.isEmpty() && rowsToSave.none(::awaitsList) && rows.none { it.check == Check.Checking || it.check == Check.Idle }

    /**
     * The save tap: first asks each pasted address about its key ([checkPasted]), then saves. Returns how many keys were saved; 0 leaves
     * the page up, with what changed on the rows: a key was refused, or an answer or a check changed what there is to save.
     * Throws on a Keystore failure.
     */
    suspend fun checkAndSave(): Int {
        if (!canSave || left) return 0
        val asked = generation; val visit = stops; val chosen = rowsToSave.map { it.id }
        saving = true; onChange()
        try {
            checkPasted()
            // a refused key is no longer one to save, so one refusal stops the whole tap
            // ...and a list its check brought to pick a model from asks first
            if (left || stops != visit || generation != asked || rowsToSave.map { it.id } != chosen || withoutAModel.isNotEmpty()) return 0
            return save()
        } finally { saving = false; onChange() }
    }

    /** Writes each chosen key under its own place. Returns how many were saved. Never one whose pasted address was not asked first. */
    private fun save(): Int {
        val s = store ?: return 0
        var saved = 0; val setups = ArrayList<Triple<Provider, String, Boolean>>(); val lists = ArrayList<() -> Unit>()
        for (row in rowsToSave) {
            if (row.destination?.fromPaste == true && !row.askedPasted) continue
            for (place in targets(row)) {
                if (place.setup == null) { saveWebSearchKey(row.found.key); continue }
                val picked = row.chosen; val mine = saved(place.setup)?.takeIf { it.model.isNotBlank() }
                val setup = when {
                    picked != null -> place.setup.withModel(picked.id).copy(equippedModels = null, modelCapabilities = ModelCapabilities.fromCapabilitySet(picked.capabilities))
                    // a place already set up keeps the model it was running
                    mine != null -> place.setup.withModel(mine.model).copy(equippedModels = null, modelCapabilities = mine.modelCapabilities)
                    else -> startingID(row, place.setup)?.takeIf { it != place.setup.model }?.let(place.setup::equipping) ?: place.setup
                }
                setups += Triple(setup, row.found.key, picked != null)
                row.list?.takeIf { it.isNotEmpty() }?.let { list -> lists += { s.listed(list, setup, row.found.key) } }
            }
            saved += 1
        }
        // With nothing in use yet the store starts on the first it is given: that is the first WITH a model (the maintainer, 2026-12-26).
        val start = setups.firstOrNull { it.first.model.isNotBlank() }
        for ((setup, key, picked) in listOfNotNull(start) + setups.filter { it !== start }) s.connect(setup, key, pickedModel = picked)
        lists.forEach { it() }   // after every key: a key that replaces another drops the old one's lists
        return saved
    }

    // Lookups

    private fun existingKey(place: Place): String? =
        if (place.setup != null) store?.credential(place.setup.endpoint) else KeyText.trimWhitespaceAndNewlines(webSearchKey()).ifEmpty { null }

    companion object {
        /**
         * The most rows one paste becomes, and the most keys being checked at one moment. Never lift either: a paste of thousands of key-shaped
         * words (a log, a source file) is then thousands of requests at once, and a page that can't draw (security review, 2026-12-23).
         */
        const val MAX_ROWS = 100
        const val MAX_CHECKS_AT_ONCE = 8
    }
}
