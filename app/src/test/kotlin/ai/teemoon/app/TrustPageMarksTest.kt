package ai.teemoon.app

// protects: every error of near.ai's SDK shows exactly once in the expert view, in the section whose check raised it, and never in none; and a check
// that couldn't finish never looks or reads like one that failed, nor one that failed like one that wasn't made: for every code and detail, on the
// shield, the steps, the sections, every enclave's card, the everyday view and the copied report. conformance/vendor/sdkerrors.json (`homes`, `marks`) has the rule, the iPhone's table; SendGateLegsTests.swift runs the same rows. The page says it alone: the gate's own answers are SendGateLegsTest's.

import ai.teemoon.confidential.CardMark
import ai.teemoon.confidential.modelEd25519PubKey
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.ModelCandidates
import ai.teemoon.confidential.NearFailureEntry
import ai.teemoon.confidential.NearHome
import ai.teemoon.confidential.SendGateLegs
import ai.teemoon.confidential.SnpAuth
import ai.teemoon.confidential.SnpLeg
import ai.teemoon.confidential.StepState
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustClaim
import ai.teemoon.confidential.TrustScopeLine
import ai.teemoon.confidential.TrustScopeText
import ai.near.inference.ErrorCode
import ai.near.inference.NearAIException
import ai.near.inference.verifier.VerifierException
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TrustPageMarksTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }); NearAIModelCatalog.tierListSeenOverride = true }
    @After fun down() { NearAIModelCatalog.tierListSeenOverride = null }

    private val kit = Json.parseToJsonElement(java.io.File("../conformance/vendor/sdkerrors.json").readText()).jsonObject
    private fun JsonObject.s(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun rows(name: String) = kit.getValue(name).jsonArray.map { it.jsonObject }
    private val evidenceSentences = kit.getValue("marks").jsonObject.getValue("evidence").jsonObject.getValue("sentences").jsonArray.map { it.jsonPrimitive.content }.toSet()

    /** The table's legs, as the session's checks; a quote checked by itself is the direct node's and the probe's. */
    private val checks = mapOf("gateway" to listOf("gateway quote"), "listed" to listOf("listed quote"), "hardware" to listOf("model host's quote", "compose manager's quote", "tls probe"), "nvidia" to listOf("nvidia"))
    private class Case(val name: String, val row: SendGateLegs.Row, val evidence: Boolean, val code: String, val home: String)
    /** One error of a page: its section in the table, whether it is evidence, and the check that raised it. */
    private data class Raised(val code: String, val home: String, val evidence: Boolean, val place: String)
    private val homes by lazy { rows("codes").associate { it.s("code")!! to it.getValue("home").jsonObject } }
    /** The section the table names for [code] as [place] raised it. */
    private fun home(code: String, place: String, amd: Boolean = false): String = when (place) {
        "nvidia" -> "gpu"; "tls probe" -> "tls"; "compose manager's quote" -> "modelEnclave"
        else -> { val leg = when (place) { "gateway quote" -> "gateway"; "listed quote", "amd" -> "listed"; else -> "hardware" }; (homes[code]?.s(leg) ?: if (leg == "gateway") "gatewayEnclave" else "hardware").let { if (it != "hardware") it else if (amd) "amd" else "intel" } }
    }

    private fun cases(): List<Case> = rows("codes").flatMap { row -> checks.flatMap { (leg, places) -> places.map { place ->
        val code = row.s("code")!!
        Case("$code on $place", SendGateLegs.ended(place, NearAIException(ErrorCode(code))), ((row["android"] as? JsonObject)?.s(leg) ?: row.s(leg)!!) in evidenceSentences, code, home(code, place))
    } } } + checks.values.flatten().map { Case("a code this build doesn't know on $it", SendGateLegs.ended(it, NearAIException(ErrorCode("quote.something_new"))), false, "quote.something_new", home("quote.something_new", it)) } + rows("details").flatMap { row ->
        val cause = (row["cause"] as? JsonObject)?.let { c -> c.s("rejected")?.let { VerifierException.Rejected(it) } ?: VerifierException.InvalidInput(c.s("invalidInput")!!) }
        val details = row.getValue("details").jsonObject.mapValues { (_, v) -> v.jsonPrimitive.let { if (it.isString) it.content else it.intOrNull } }
        val e = NearAIException(ErrorCode(row.s("code")!!), details, row.s("retryable") == "true", cause); val amd = row.s("amd")
        (if (amd != null) listOf("amd") else checks.getValue(row.s("leg")!!)).map { place ->
            Case("${row.s("note")}: ${row.s("code")} $details on $place", SendGateLegs.ended(place, e, attached = amd == "attached"), (row.s("androidSentence") ?: row.s("sentence")!!) in evidenceSentences, row.s("code")!!, home(row.s("code")!!, place, amd != null))
        }
    }

    private fun shown(s: ConfidentialSession) = trustSnapshot(s, s.activeProvider)
    private fun mark(evidence: Boolean) = kit.getValue("marks").jsonObject.getValue(if (evidence) "evidence" else "unfinished").jsonObject
    private val states = mapOf("red" to StepState.STUCK, "orange" to StepState.UNCHECKED)

    /** One section as the expert view draws it, or a step's: its name in the table, its mark, its words and its errors. */
    private class Shown(val home: String, val state: StepState?, val words: List<String>, val errors: List<NearFailureEntry>, val hasLink: Boolean = false)

    private fun sections(x: TrustSnapshot): List<Shown> {
        fun state(node: ChainNode) = when (node.status) { ChainNode.Status.FAIL -> StepState.STUCK; ChainNode.Status.ALERT -> StepState.UNCHECKED; else -> null }
        val steps = mapOf("target" to "encryptionTarget", "bound" to "key")
        return x.expertNodes.map { Shown(steps[it.id] ?: it.id, state(it), listOfNotNull(it.title, it.detail, it.line), it.errors, it.jumpTitle != null) } +
            x.expert.hardware.map { Shown(mapOf("intel tdx quote" to "intel", "amd hardware report" to "amd")[it.label] ?: "gpu", it.state, listOfNotNull(it.detail, it.line), it.errors, it.jump != null) } +
            listOfNotNull(x.expert.transport).map { Shown("tls", it.state, listOfNotNull(it.detail, it.line), it.errors) } +
            mapOf(NearHome.MODEL_ENCLAVE to "modelEnclave", NearHome.GATEWAY_ENCLAVE to "gatewayEnclave").mapNotNull { (home, name) -> x.expert.errors[home]?.let { Shown(name, it.state, listOfNotNull(it.sentence, it.line), it.entries) } }
    }

    /** What the page breaks of the rule; empty when nothing. */
    private fun broken(x: TrustSnapshot, evidence: Boolean, errors: List<Raised>): List<String> = buildList {
        fun never(evidence: Boolean) = mark(evidence).getValue("never").jsonArray.map { it.jsonPrimitive.content } + if (evidence) emptyList() else listOf("another enclave")
        fun words(what: String, text: String, never: List<String>) { never.filter { it in text.replace(keyTitle, "").replace(stepTitle, "") }.forEach { add("$what says \"$it\": $text") } }
        if (x.heroTone != (if (evidence) TrustTone.FAILED else TrustTone.ADVISORY)) add("the shield is ${x.heroTone}")
        words("the header", x.verdict.heroSubtitle, never(evidence) - "another enclave")
        addAll(steps(x, evidence, errors)); addAll(copied(x, errors)); if (errors.isNotEmpty()) { addAll(cards(x, errors)); addAll(quotes(x, errors)) }
        val shown = sections(x)
        for ((code, home, its) in errors) {
            val at = shown.filter { s -> s.errors.any { it.failure.code == code } }
            if (at.map { it.home } != listOf(home)) add("$code is at ${at.map { it.home }}, not at $home")
            at.forEach { s ->
                val worst = errors.any { it.home == home && it.evidence }
                if (s.state != states.getValue(mark(worst).s("section")!!)) add("$home is ${s.state}")
                s.words.forEach { words(home, it, never(worst)) }
            }
        }
        // red only where the check's own evidence is; every other mark is a check that depends on one of these, says which, and claims no pass
        for (s in shown) {
            val own = s.errors.isNotEmpty() && s.errors.any { !it.failure.isUnfinished }
            if (s.state == StepState.STUCK && !own && !(s.home == "key" && errors.any { it.evidence && it.place in setOf("listed quote", "amd") })) add("${s.home} is red with no evidence of its own: ${s.words}")
            if (s.state != StepState.UNCHECKED || s.errors.isNotEmpty()) continue
            if (!s.hasLink && s.home != "encryptionTarget") add("${s.home} depends on a check it has no link to")
            // "failed" is said only of the check that has evidence, and "didn't finish" only of one that has none
            for (word in s.words) for ((home, line) in kit.getValue("depends").jsonObject.mapValues { it.value.jsonObject }) {
                val refused = errors.any { it.evidence && (it.home == home || mapOf("gateway quote" to "gatewayEnclave", "model host's quote" to "modelEnclave")[it.place] == home) }
                val held = heldBy(home)
                if (word == held.s("failed") && !refused || word in setOf(held.s("unfinished"), held.s("asks")) && refused) add("${s.home} says $word")
                if (word == line.s("failed") && !refused || word == line.s("unfinished") && refused) add("${s.home} says $word")
            }
            s.words.filter { "failed" in it && it !in depends && !(s.home == "key" && it in holds(evidence = true, offered = false)) }.forEach { add("${s.home} says $it") }
            if (s.words.any { "report_data" in it || "are genuine" in it }) add("${s.home} still says ${s.words}")
        }
        if (x.expertNodes.any { it.id == "bound" && it.jumpTitle != null && it.errors.isNotEmpty() }) add("the key's step has an error and a link to another")
        if (errors.any { it.evidence == evidence } && shown.any { s -> s.errors.any { it.failure.code == null } }) add("a rule of teemoon's is shown beside the error behind it")
        if (x.failure == null) add("no failure")
    }

    private val stepTitle = kit.getValue("everyday").jsonObject.s("stepTitle")!!
    private val keyTitle = kit.getValue("everyday").jsonObject.s("keyTitle")!!
    private val depends = kit.getValue("depends").jsonObject.values.map { it.jsonObject.s("failed") }
    private val keyStands = kit.getValue("keyStands").jsonArray.map { it.jsonPrimitive.content }.toSet()
    private fun heldBy(home: String) = kit.getValue("holds").jsonObject.getValue(home).jsonObject
    /** What the step of a proven key may say while another check holds the send. */
    private fun holds(evidence: Boolean, offered: Boolean): Set<String> = kit.getValue("depends").jsonObject.values.mapNotNull { it.jsonObject.s("waits") }.toSet() +
        kit.getValue("holds").jsonObject.values.flatMap { h -> (if (evidence) listOf("failed", "quote", "other") else listOf(if (offered) "asks" else "unfinished")).mapNotNull { h.jsonObject.s(it) } }
    private val dependent = kit.getValue("marks").jsonObject.getValue("dependent").jsonObject

    /** Each enclave's card: the worst of what was said about its own report, and the caption that calls the code the published one only over a quote that passed. */
    private fun cards(x: TrustSnapshot, errors: List<Raised>): List<String> = buildList {
        val reports = mapOf(NearHome.GATEWAY_ENCLAVE to setOf("gateway quote"), NearHome.MODEL_ENCLAVE to setOf("model host's quote", "compose manager's quote"))
        for ((card, name) in mapOf(NearHome.GATEWAY_ENCLAVE to "gatewayEnclave", NearHome.MODEL_ENCLAVE to "modelEnclave")) {
            val about = errors.filter { it.place in reports.getValue(card) && it.home != "encryptionTarget" || it.home == name }; val refused = about.filter { it.evidence }
            val want = when { refused.any { it.home == "intel" } -> CardMark.QUOTE_FAILED; refused.isNotEmpty() -> CardMark.FAILED; about.isNotEmpty() -> CardMark.UNCHECKED; else -> CardMark.PASSED }
            if (x.expert.cards[card] != want) add("the $name card is ${x.expert.cards[card]}, not $want")
        }
        if ((x.expert.knownCodeIntro == null) != (x.expert.cards[NearHome.MODEL_ENCLAVE] != CardMark.PASSED)) add("the published-build caption stands over a card that is ${x.expert.cards[NearHome.MODEL_ENCLAVE]}: ${x.expert.knownCodeIntro}")
    }

    private val quotes = kit.getValue("quotes").jsonObject

    /** Nothing that rests on a quote that was refused or couldn't be checked is green, or ticked, or a pass in the copied report; what rests on another quote is as it was. */
    private fun quotes(x: TrustSnapshot, errors: List<Raised>): List<String> = buildList {
        val unproven = quotes.getValue("unproven").jsonObject; fun list(key: String) = unproven.getValue(key).jsonArray.map { it.jsonPrimitive.content }
        val nodes = errors.any { it.place == "model host's quote" }; val managers = errors.any { it.place == "compose manager's quote" }; val gateways = errors.any { it.place == "gateway quote" && it.home != "encryptionTarget" }
        val proof = x.expert.proofs.getValue(NearHome.MODEL_ENCLAVE); val scope = x.expert.scope!!
        if (proof.quote == nodes) add("the model enclave's quote stands: ${proof.quote}")
        if (x.expert.proofs.getValue(NearHome.GATEWAY_ENCLAVE).quote == gateways) add("the gateway's quote stands: ${!gateways}")
        val own = TrustScopeText.bootLogLine(ai.teemoon.confidential.BootLogReplay.Matches, proof)!!
        val names = nodes || x.expert.errors[NearHome.MODEL_ENCLAVE]?.entries.orEmpty().any { it.failure.code in setOf("measurement.event_log_invalid", "measurement.rtmr3_mismatch") }
        if ((own.text == quotes.s("bootLog")) != names || (own.tone == TrustScopeLine.Tone.QUIET) != names) add("the boot log's line is \"${own.text}\", ${own.tone}")
        val seat = ai.teemoon.confidential.ComposeManagerSeat("a".repeat(64), "a".repeat(64), ai.teemoon.confidential.ComposeManagerSeat.Source.DEPLOY_LOG)
        val service = ai.teemoon.confidential.RunningService("model", "f.yaml", null, "b".repeat(40), null, null)
        val lines = listOfNotNull(TrustScopeText.actionLogLine(scope.deployLogBinding, proof)?.let { it to (nodes || managers) },
            TrustScopeText.composeManagerLine(seat, proof)!! to (nodes || managers), TrustScopeText.runningRow(service, ai.teemoon.confidential.ComposeFileCheck.Matches, proof).state!! to (nodes || managers))
        for ((line, grey) in lines) {
            if (grey && (line.tone == TrustScopeLine.Tone.PROVEN || list("never").any { it in line.text })) add("\"${line.text}\" is ${line.tone} over a quote that doesn't stand")
            if (!grey && line.tone == TrustScopeLine.Tone.QUIET) add("\"${line.text}\" is grey over a quote that stands")
        }
        val both = nodes || gateways; val answered = x.summary.copy(verifiedResponseCount = 2)
        fun report(s: ai.teemoon.confidential.AttestationSummary) = s.shareText(0, s.verifiedResponseCount, 0, rows = x.expert.rowEnds, proofs = x.expert.proofs).lines()
        fun passed(s: ai.teemoon.confidential.AttestationSummary) = report(s).first { it.startsWith("Checks passed") }.substringAfter(": ").substringBefore("/").toInt()
        val report = report(answered)
        for ((name, without) in mapOf("a reply's signature" to answered.copy(verifiedResponseCount = 0), "the images" to answered.copy(imageProvenance = null)))
            if (passed(answered) - passed(without) != (if (both) 0 else 1)) add("$name ${if (both) "is" else "isn't"} counted in \"Checks passed\"")
        for ((start, grey) in mapOf("Gateway TDX" to gateways, "Gateway Cert" to gateways, "GPU Node TDX" to nodes, "GPU Node Cert" to nodes, "Code identity" to both, "Attestation freshness" to both, "Image provenance" to both, "Response signatures" to both)) {
            val line = report.firstOrNull { it.startsWith(start) } ?: continue
            if (grey && list("report").any { it in line.substringAfter(": ").lowercase().replace("invalid", "") }) add("the copied report says \"$line\"")
            if (!grey && unproven.s("reportSays")!! in line) add("the copied report says \"$line\" over a quote that stands")
        }
    }

    /** The key's step of both views (`marksRule`): never grey while sending is held, red only where a quote that proves the key was refused; and nothing green. */
    private fun steps(x: TrustSnapshot, evidence: Boolean, errors: List<Raised>): List<String> = buildList {
        val everyday = TrustChain.everyday(x.verdict.everydayLadder, halted = x.chainHalted); val sealed = everyday.first { it.id == "sealed" }; val bound = x.expertNodes.first { it.id == "bound" }
        if (x.verdict.sendPolicy == ai.teemoon.confidential.TrustSendPolicy.ALLOW) return@buildList
        val words = kit.getValue("everyday").jsonObject; val offered = x.sendChoices.any { it is E2EESendChoice.SendAnyway || it == E2EESendChoice.SendSealedUnconfirmed }
        if (x.verdict.heroTitle != (if (offered) "sending paused" else "sending blocked")) add("the title is \"${x.verdict.heroTitle}\"")
        fun marked(n: ChainNode) = (n.status == ChainNode.Status.FAIL || n.status == ChainNode.Status.ALERT) && !n.dimmed
        if (!marked(sealed) || !marked(bound)) add("the key's step is grey or green: ${sealed.status}, ${bound.status}")
        // refused only for what is read after the key: the quote stands, and the key with it
        val ofTheKey = errors.filter { it.place in setOf("listed quote", "amd") && !(it.place == "listed quote" && it.code in keyStands) }; val refused = ofTheKey.any { it.evidence }
        val lead = words.getValue("lead").jsonObject.s(if (evidence) "blocked" else if (offered) "confirm" else "unfinished")
        if (ofTheKey.isEmpty() && errors.isNotEmpty()) {
            if (sealed.status != ChainNode.Status.ALERT || sealed.title != "locked to ${x.modelName}'s key") add("the everyday step of a proven key is ${sealed.status}, \"${sealed.title}\"")
            if (x.verdict.heroSubtitle != "$lead ${sealed.detail}" || sealed.detail.isEmpty() || "is sent" in sealed.detail) add("the everyday step says \"${sealed.detail}\" under \"${x.verdict.heroSubtitle}\"")
            if (errors.none { it.home == "key" }) {
                if (bound.status != ChainNode.Status.ALERT || !bound.title.startsWith("key in ")) add("the key's step of a proven key is ${bound.status}, \"${bound.title}\"")
                if (bound.detail !in holds(evidence, offered) || bound.jumpTarget == null) add("the key's step says \"${bound.detail}\", link ${bound.jumpTarget}")
                if ("not confirmed" in bound.detail) add("a proven key's step says \"${bound.detail}\"")
                val report = mapOf("gateway quote" to "gatewayEnclave", "model host's quote" to "modelEnclave")
                errors.singleOrNull()?.takeIf { it.evidence && it.place in setOf("listed quote", "nvidia") }?.let { e -> if (bound.detail != heldBy(e.home).s("failed")) add("the key's step doesn't name what holds the send: ${bound.detail}") }
                errors.singleOrNull { it.evidence && it.home in setOf("intel", "amd") && it.place in report }?.let { e -> if (errors.size == 1 && bound.detail != heldBy(report.getValue(e.place)).s("failed")) add("the key's step doesn't name the enclave: ${bound.detail}") }
            }
        } else if (errors.isNotEmpty()) {
            if (sealed.status != (if (refused) ChainNode.Status.FAIL else ChainNode.Status.ALERT)) add("the everyday step of a key that isn't proven is ${sealed.status}")
            if (!offered && (sealed.title != stepTitle || sealed.detail != words.s("refused")!!.replace("{device}", "your phone").replace("{model}", x.modelName))) add("the everyday step says \"${sealed.title}: ${sealed.detail}\"")
            val quote = ofTheKey.any { it.evidence && it.home in setOf("intel", "amd") }
            if (errors.none { it.home == "key" }) {
                val want = if (quote) setOf(words.s("quoteTitle"), "key matched, hardware report failed") else setOf(keyTitle)
                if (bound.title !in want || (bound.status == ChainNode.Status.FAIL) != quote || bound.jumpTarget == null) add("the key's step is ${bound.status}, \"${bound.title}\", link ${bound.jumpTarget}")
            } else if (errors.any { it.place == "listed quote" && it.code == "binding.report_data_mismatch" } && (bound.status != ChainNode.Status.FAIL || bound.title != words.s("notFoundTitle")))
                add("the step of a key its report doesn't hold is ${bound.status}, \"${bound.title}\"")
        }
        for ((view, nodes) in listOf("everyday" to everyday, "expert" to x.expertNodes)) {
            nodes.filter { quotes.s("held")!! in it.detail + it.part?.detail }.forEach { add("the $view step ${it.id} says \"${quotes.s("held")}\" while sending is held") }
            nodes.filter { it.part != null && (marked(it) || it.part.title != kit.getValue("everyday").jsonObject.s("whoTitle")) }.forEach { add("the $view step ${it.id} says who gets a key that isn't proven") }
            val failed = nodes.indexOfFirst { it.status == ChainNode.Status.FAIL }.let { if (it < 0) 0 else it }
            nodes.drop(failed + 1).filter { !it.dimmed && it.status in setOf(ChainNode.Status.OK, ChainNode.Status.PENDING) }.forEach { add("the $view step ${it.id} is ${it.status} while sending is held") }
        }
    }

    /** The copied report's lines: a hardware line says the end of its own check, or that it isn't confirmed where another check of the report ended first. */
    private fun copied(x: TrustSnapshot, errors: List<Raised>): List<String> = buildList {
        val at = x.reportText.lines().takeWhile { !it.startsWith("Checks passed") }.drop(1)
        fun list(o: JsonObject) = o.getValue("report").jsonArray.map { it.jsonPrimitive.content }
        fun check(line: String, never: List<String>) = never.filter { it in line.lowercase() }.forEach { add("the copied report says \"$line\"") }
        if (errors.none { it.evidence }) at.forEach { check(it, list(mark(false))) }
        for ((row, prefix) in mapOf(NearHome.INTEL to "Intel DCAP", NearHome.AMD to "amd hardware report", NearHome.GPU to "NVIDIA GPU")) {
            val line = at.firstOrNull { it.startsWith(prefix) } ?: continue
            val shown = x.expert.hardware.first { it.label.startsWith(if (row == NearHome.INTEL) "intel" else if (row == NearHome.AMD) "amd" else "nvidia") }
            when {
                shown.jump != null -> { check(line, list(dependent)); if (dependent.s("reportSays")!! !in line) add("the copied report says \"$line\" of a row that depends on another") }
                shown.state == StepState.STUCK -> check(line, list(mark(true)) + "not confirmed")
                shown.state == StepState.UNCHECKED -> check(line, list(mark(false)))
            }
            if ("TCB: upToDate" in line && shown.state != StepState.DONE) add("the copied report gives another quote's level: \"$line\"")
        }
    }

    private fun report(all: List<Pair<String, List<String>>>) {
        val bad = all.filter { it.second.isNotEmpty() }
        assertTrue("${bad.size} of ${all.size} pages break the rule:\n" + bad.joinToString("\n") { (name, why) -> "$name: ${why.joinToString("; ")}" }, bad.isEmpty())
    }

    @Test fun everyCodeLooksLikeWhatItIsEverywhere() {
        val all = cases(); assertTrue("the table has its rows", all.size > 58 * 5)
        report(all.map { c -> c.name to broken(shown(SendGateLegs.session(c.row)), c.evidence, listOf(Raised(c.code, c.home, c.evidence, c.row.leg))) })
    }

    /** Evidence beside a check that couldn't finish: the shield is the evidence's, and each error is in its own section with its own mark. */
    @Test fun aRefusalBesideAnUnfinishedCheckReadsAsTheRefusal() = report(SendGateLegs.together.filter { it.refused.leg != it.other.leg }.map { pair ->
        val all = listOf(pair.refused to true, pair.other to false).map { (row, its) -> Raised(row.error!!.code.value, home(row.error!!.code.value, row.leg, row.leg == "amd"), its, row.leg) }
        // one code of two checks is two errors under one name: each is looked for in its own section by the single rows above
        val twice = all[0].code == all[1].code
        pair.name to broken(shown(SendGateLegs.session(pair.refused, pair.other)), true, all).filterNot { twice && "${all[0].code} is at" in it }
    })

    /** The model's own AMD report that AMD was too busy for: the key's step couldn't be checked, and says why. */
    @Test fun anAmdKeyNobodyCouldCheckIsNoFailedKey() {
        val s = SendGateLegs.session(); val record = s.attestation!!
        val busy = SnpLeg(SnpAuth.Busy("busy"), ModelCandidates.Why.HARDWARE_BUSY, record.modelEd25519PubKey!! + ByteArray(32), null)
        s.attestation = record.copy(modelSnp = busy, modelIntelQuote = "", modelQuoteVerification = busy.verification)
        val x = shown(s); val bound = x.expertNodes.single { it.id == "bound" }
        assertEquals(listOf(TrustTone.ADVISORY, TrustClaim.Status.ALERT, ChainNode.Status.ALERT), listOf(x.heroTone, x.verdict.everydayClaims.single { it.id == "sealed" }.status, bound.status))
        assertEquals("waiting for AMD's hardware check.", bound.detail); assertEquals("genuine hardware", bound.jumpTarget)
        assertEquals(ai.teemoon.confidential.TrustSendPolicy.BLOCK, x.verdict.sendPolicy)
    }

    /** near.ai couldn't be reached at all: no key, nothing found, and no step still spinning. */
    @Test fun noRecordIsNoFailedKey() {
        val s = SendGateLegs.session().also { it.attestation = null; it.attestationFetchFailed = true }; val x = shown(s)
        assertEquals(emptyList<String>(), broken(x, false, emptyList()).filterNot { "is UNCHECKED" in it })
        assertEquals(listOf("couldn't reach near.ai to check this model.", "waiting for the model's key.", "waiting for the model's key."), x.expertNodes.drop(1).map { it.detail })
        assertTrue(x.expertNodes.drop(1).all { it.status == ChainNode.Status.ALERT && !it.dimmed })
    }

    /** AMD was busy when teemoon probed the node: the probe's row couldn't be checked. */
    @Test fun aProbeAmdWasTooBusyForIsNoFailedCertificate() {
        val s = SendGateLegs.session().also { it.tlsAttestation = TlsAttestation.Failed(ai.teemoon.confidential.ReadEnclaveReason.TLS_SNP_FAILED + "hardware_busy)") }
        val x = shown(s); val row = x.expert.transport!!
        assertEquals(StepState.UNCHECKED, row.state); assertTrue(row.detail, "failed" !in row.detail)
    }

    /** The key's step of a proven key names what the probe refused, and never says the key isn't confirmed. */
    @Test fun aRefusedProbeHoldsAProvenKey() {
        val probe = heldBy("probe")
        for ((code, said) in mapOf(ErrorCode.QUOTE_VERIFICATION_FAILED to probe.s("quote"), ErrorCode.BINDING_NONCE_MISMATCH to probe.s("other"), ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH to heldBy("tls").s("failed"))) {
            val bound = shown(SendGateLegs.session(SendGateLegs.ended("tls probe", NearAIException(code)))).expertNodes.single { it.id == "bound" }
            assertEquals(code.value, listOf("key in the TDX quote", said, "model node's tls key"), listOf(bound.title, bound.detail, bound.jumpTarget))
        }
    }

    /** The waiting line names the maker whose own check is open: a listed AMD machine's is AMD's, though the key was read with an Intel quote. */
    @Test fun theWaitNamesTheMakerWhoseCheckIsOpen() {
        val busy = NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, mapOf("service" to "amd_kds", "reason" to "busy"))
        val out = NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, mapOf("service" to "intel_pcs", "reason" to "unreachable"))
        for ((row, home) in mapOf(SendGateLegs.ended("amd", busy) to NearHome.AMD, SendGateLegs.ended("listed quote", out) to NearHome.INTEL)) {
            val x = shown(SendGateLegs.session(row)); val bound = x.expertNodes.single { it.id == "bound" }
            assertEquals(listOf(home, "key not confirmed", home.waits, ChainNode.Status.ALERT), listOf(x.summary.keyUnfinished, bound.title, bound.detail, bound.status))
        }
    }

    /** The probe's row and the header name what the probe refused: the node's quote, its nonce, or its certificate. */
    @Test fun aRefusedProbeSaysWhatWasRefused() {
        val said = mapOf(ErrorCode.QUOTE_VERIFICATION_FAILED to "readQuote", ErrorCode.BINDING_NONCE_MISMATCH to "nonce", ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH to "nodeCertificate").mapValues { (code, _) ->
            shown(SendGateLegs.session(SendGateLegs.ended("tls probe", NearAIException(code)))).let { listOf(it.expert.transport!!.state, it.expert.transport.detail, it.verdict.heroSubtitle.removePrefix("sending is blocked. ").substringBefore(".")) }
        }
        val sentences = kit.getValue("sentences").jsonObject
        assertEquals(mapOf(ErrorCode.QUOTE_VERIFICATION_FAILED to "readQuote", ErrorCode.BINDING_NONCE_MISMATCH to "nonce", ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH to "nodeCertificate")
            .mapValues { (_, key) -> sentences.getValue(key).jsonObject.s("text")!!.let { listOf(StepState.STUCK, it, it.substringBefore(".")) } }, said)
    }

    /** A block greys what proves nothing now; a check that couldn't finish keeps its own mark under it, and nothing after it is green. */
    @Test fun aBlockKeepsTheUnfinishedMarkAndNothingGreen() {
        val busy = NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, mapOf("service" to "amd_kds", "reason" to "busy"))
        val x = shown(SendGateLegs.session(SendGateLegs.ended("amd", busy)))
        assertEquals(ai.teemoon.confidential.TrustSendPolicy.BLOCK, x.verdict.sendPolicy)
        val everyday = TrustChain.everyday(x.verdict.everydayLadder, halted = x.chainHalted)
        for ((id, nodes) in listOf("sealed" to everyday, "bound" to x.expertNodes)) {
            val at = nodes.indexOfFirst { it.id == id }
            assertEquals(ChainNode.Status.ALERT to false, nodes[at].status to nodes[at].dimmed)
            assertTrue(nodes.drop(at + 1).all { it.dimmed || it.status == ChainNode.Status.ALERT })
        }
    }

    /** protects: the page says "sending blocked" wherever the gate offers no way to send, and "sending paused" only where it does: every row of the shared table. */
    @Test fun theTitleSaysWhatTheGateDoes() {
        val rows = SendGateLegs.rows; assertEquals(80, rows.size)
        val wrong = rows.mapNotNull { row ->
            val x = shown(SendGateLegs.session(row))
            val title = when { row.gate == "allow" -> null; row.offersSend -> "sending paused"; else -> "sending blocked" }
            val lead = kit.getValue("everyday").jsonObject.getValue("lead").jsonObject.s(if (row.evidence) "blocked" else if (row.offersSend) "confirm" else "unfinished")
            val said = x.verdict.heroTitle.takeIf { x.verdict.sendPolicy != ai.teemoon.confidential.TrustSendPolicy.ALLOW }
            if (said != title || title != null && !x.verdict.heroSubtitle.startsWith("$lead ")) "${row.name}: gate ${row.gate}, \"$said\", \"${x.verdict.heroSubtitle}\"" else null
        }
        assertEquals(emptyList<String>(), wrong)
    }
}
