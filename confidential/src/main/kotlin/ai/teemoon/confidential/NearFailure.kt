// ports: Packages/NearAITrust/Sources/NearAITrust/NearFailure.swift, NearFailureReport.swift, NearFailureLog.swift (1.2.2, 2026-12-25)
//
// One failed or unfinished check as the trust page may show it: the code and details of near.ai's SDK, or a rule of teemoon's. Display only: no
// gate reads one ([NearSdk.outcome] is the verdict, and it is made without this type; VerifyValuesGateGuardTest). Every text in it went through
// [NearFailureText]: draw it as it is, never as markdown and never as a link.
package ai.teemoon.confidential

import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.NearAIException
import ai.teemoon.nearai.verifier.VerifierException
import java.io.IOException

class NearFailure private constructor(
    /** The SDK's code as it is; null when the SDK gave none ([isTeemoons]). */
    val code: String?,
    /** A rule teemoon keeps itself: never shown as the SDK's. */
    val isTeemoons: Boolean,
    val maker: Maker?,
    val fields: List<Field>,
    /** The SDK's word on whether asking again can help; null for teemoon's own rules. */
    val isRetryable: Boolean?,
    /** The verifier's words for a refusal, or the network's name for a failed request. */
    val words: String?,
    val sentence: Sentence,
    /** Nothing was decided about the evidence. */
    val isUnfinished: Boolean,
    /** Where a rule of teemoon's with no code belongs; null: its maker's row. */
    private val ownHome: NearHome? = null,
) {
    enum class Maker { INTEL, AMD, NVIDIA }

    /** [value] null: a detail this build has no rule for. Its name is shown and its value never is. */
    data class Field(val name: String, val value: String?)

    /** The everyday sentence, by its name in conformance/vendor/sdkerrors.json, and its words: a sentence that already had words keeps them, from where they live. */
    enum class Sentence(val key: String, private val words: () -> String) {
        GATEWAY_UNREAD("gatewayUnread", { GatewayNoEvidence.REASON_LINE }),
        LIST_UNREAD("listUnread", { ListedEnclaveReason.LIST_FAILED }),
        KEY_REJECTED("keyRejected", { TrustScopeText.KeyRejected.REASON }),
        INTEL_UNREACHABLE("intelUnreachable", { ConfidentialSession.INTEL_UNREACHABLE }),
        INTEL_BUSY("intelBusy", { NearFailureCopy.INTEL_BUSY }),
        INTEL_REVOCATION("intelRevocation", { ConfidentialSession.INTEL_CRL_STALE }),
        QUOTE_HERE("quoteHere", { ConfidentialSession.DCAP_LOCAL_FAULT }),
        AMD_UNREACHABLE("amdUnreachable", { ListedEnclaveReason.AMD_UNREACHABLE }),
        AMD_BUSY("amdBusy", { ListedEnclaveReason.AMD_BUSY }),
        AMD_UNUSABLE("amdUnusable", { ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE }),
        AMD_REVOCATION("amdRevocation", { ListedEnclaveReason.AMD_CRL_STALE }),
        AMD_HERE("amdHere", { ListedEnclaveReason.AMD_LOCAL_FAULT }),
        AMD_NOT_JUDGED("amdNotJudged", { ListedEnclaveReason.AMD_UNKNOWN_CPU }),
        AMD_REFUSED("amdRefused", { ListedEnclaveReason.AMD_REPORT_FAILED }),
        NVIDIA_UNREACHABLE("nvidiaUnreachable", { NearFailureCopy.NVIDIA_UNREACHABLE }),
        NVIDIA_BUSY("nvidiaBusy", { NearFailureCopy.NVIDIA_BUSY }),
        NVIDIA_UNUSABLE("nvidiaUnusable", { NearFailureCopy.NVIDIA_UNUSABLE }),
        NVIDIA_CLOCK("nvidiaClock", { NrasVerification.CLOCK }),
        GPU_REFUSED("gpuRefused", { FailedCheck.GPU_EVIDENCE.sentence!! }),
        NVIDIA_ANSWER("nvidiaAnswer", { NearFailureCopy.NVIDIA_ANSWER }),
        NOT_LOADED("notLoaded", { ListedEnclaveReason.ENGINE_UNAVAILABLE }),
        UNFINISHED("unfinished", { NearFailureCopy.UNFINISHED }),
        GATEWAY_QUOTE("gatewayQuote", { NearFailureCopy.GATEWAY_QUOTE }),
        GATEWAY_CERTIFICATE("gatewayCertificate", { GatewayTLSBinding.REASON_LINE }),
        GATEWAY_BOOT_LOG("gatewayBootLog", { GatewayBootLog.REASON_LINE }),
        LISTED_QUOTE("listedQuote", { FailedCheck.LISTED_QUOTE.sentence!! }),
        LISTED_FAILED("listedFailed", { ListedEnclaveReason.ENCLAVE_FAILED }),
        LISTED_BOOT_LOG("listedBootLog", { ListedEnclaveReason.BOOT_LOG }),
        READ_QUOTE("readQuote", { FailedCheck.READ_QUOTE.sentence!! }),
        CODE("code", { ReadEnclaveReason.CODE }),
        CODE_MISMATCH("codeMismatch", { FailedCheck.CODE_MISMATCH.sentence!! }),
        KEY_NOT_BOUND("keyNotBound", { ReadEnclaveReason.KEY_NOT_BOUND }),
        NODE_CERTIFICATE("nodeCertificate", { "the model node's tls certificate doesn't match its attestation." }),
        NONCE("nonce", { FailedCheck.NONCE.sentence!! });

        val text: String get() = words()
    }

    /** The expert view's one section for it, by its code and [at] (conformance/vendor/sdkerrors.json, `home`). Total: a code this build doesn't know has one too. */
    fun home(at: NearReportPlace): NearHome {
        val hardware = if (maker == Maker.AMD) NearHome.AMD else NearHome.INTEL
        return when {
            maker == Maker.NVIDIA -> NearHome.GPU
            at == NearReportPlace.Probe -> NearHome.TLS
            at == NearReportPlace.List -> NearHome.TARGET
            at == NearReportPlace.NodeManager -> NearHome.MODEL_ENCLAVE
            code == null -> ownHome ?: hardware
            at == NearReportPlace.Gateway -> if (code in OF_THE_HARDWARE) hardware else NearHome.GATEWAY_ENCLAVE
            code in OF_THE_KEY -> NearHome.KEY
            code in OF_THE_ENCLAVE -> NearHome.MODEL_ENCLAVE
            else -> hardware
        }
    }

    /** Asking again may still end it: a service that didn't answer, or an error the SDK calls retryable. */
    val mayResolve: Boolean get() = isUnfinished && (isRetryable == true || sentence in OUTAGES)

    /** The wait a busy service named differs by milliseconds from one machine to the next: it is no other error. */
    internal fun alike(other: NearFailure): Boolean = withoutWait().same(other.withoutWait())
    private fun withoutWait() = NearFailure(code, isTeemoons, maker, fields.filter { it.name != "retryAfterMs" }, isRetryable, words, sentence, isUnfinished, ownHome)
    private fun same(o: NearFailure) = code == o.code && isTeemoons == o.isTeemoons && maker == o.maker && fields == o.fields && isRetryable == o.isRetryable &&
        words == o.words && sentence == o.sentence && isUnfinished == o.isUnfinished
    override fun equals(other: Any?) = other is NearFailure && same(other)
    override fun hashCode() = 31 * (code?.hashCode() ?: 0) + fields.hashCode()
    override fun toString() = "NearFailure(${code ?: words}, $sentence)"

    companion object {
        private val OUTAGES = setOf(Sentence.GATEWAY_UNREAD, Sentence.LIST_UNREAD, Sentence.INTEL_UNREACHABLE, Sentence.INTEL_BUSY, Sentence.AMD_UNREACHABLE, Sentence.AMD_BUSY,
            Sentence.NVIDIA_UNREACHABLE, Sentence.NVIDIA_BUSY)

        /** The check a held send names ended on a service that gave no answer. */
        fun isOutage(failure: CheckFailure): Boolean = failure.check == FailedCheck.NEAR_UNREACHABLE || failure.check == FailedCheck.LIST_NOT_LOADED || OUTAGES.any { it.text == failure.line }

        /** What [e] says on [leg]. [amd]: what teemoon made of it, for an SEV-SNP report. */
        internal fun of(e: NearAIException, leg: NearSdk.Leg, amd: SnpAuth? = null): NearFailure {
            val own = e.cause is TeemoonsRule
            return NearFailure(NearFailureText.clean(e.code.value, NearFailureText.NAME), own,
                if (leg == NearSdk.Leg.NVIDIA) Maker.NVIDIA else if (amd != null || e.details["service"] == "amd_kds") Maker.AMD else Maker.INTEL,
                fields(e.details), if (own) null else e.isRetryable, words(e.cause), amd(e, leg, amd) ?: sentence(e, leg),
                if (amd != null) amd !is SnpAuth.Failed else NearSdk.outcome(e, leg) != NearSdk.Outcome.HARD)
        }

        /** An AMD report's sentence. One refused for what the quote holds, its key or its code, says that: the quote itself stood. */
        private fun amd(e: NearAIException, leg: NearSdk.Leg, amd: SnpAuth?): Sentence? =
            if (amd is SnpAuth.Failed && (e.code.value.startsWith("binding.") || e.code.value.startsWith("measurement."))) refused(e.code, leg) else amd?.let(::sentence)

        /** A rule of teemoon's own, in its own words. */
        fun teemoons(words: String, sentence: Sentence, maker: Maker? = null, isUnfinished: Boolean = false, home: NearHome? = null) =
            NearFailure(null, true, maker, emptyList(), null, NearFailureText.clean(words), sentence, isUnfinished, home)

        /** A rule of teemoon's own on an AMD report. */
        internal fun teemoons(auth: SnpAuth): NearFailure = when (auth) {
            is SnpAuth.Failed -> teemoons("amd sev-snp: ${auth.reason}", sentence(auth), Maker.AMD)
            is SnpAuth.Unreachable -> teemoons(auth.reason, sentence(auth), Maker.AMD, true)
            is SnpAuth.Busy -> teemoons(auth.reason, sentence(auth), Maker.AMD, true)
            is SnpAuth.Fault -> teemoons(auth.reason, sentence(auth), Maker.AMD, true)
            is SnpAuth.RevocationUnchecked -> teemoons(auth.reason, sentence(auth), Maker.AMD, true)
            is SnpAuth.CollateralUnusable -> teemoons(auth.reason, sentence(auth), Maker.AMD, true)
            is SnpAuth.Verified -> error("a pass is no failure")
        }

        /**
         * The details shown with their value, in this order. Never add one that can hold a reply's body, a key or a message: an unlisted
         * detail is shown by name alone.
         */
        private val SHOWN = listOf("service", "collateral", "reason", "status", "rejectionCode", "verifier", "kid", "expected", "actual", "expectedBytes", "actualBytes",
            "limit", "field", "resource", "source", "matches", "sigstore", "trusted_root", "trusted_root_store", "retryAfterMs")
        private const val MOST_UNKNOWN = 8

        private val OF_THE_HARDWARE = setOf(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, ErrorCode.QUOTE_VERIFICATION_FAILED, ErrorCode.QUOTE_INVALID_RESULT,
            ErrorCode.QUOTE_UNSUPPORTED_REPORT_TYPE, ErrorCode.POLICY_DEBUG_ENABLED, ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED, ErrorCode.VERIFIER_ENGINE_UNAVAILABLE).map { it.value }.toSet()
        private val OF_THE_KEY = setOf(ErrorCode("api.stale_model_key"), ErrorCode.BINDING_NONCE_MISMATCH, ErrorCode.BINDING_REPORT_DATA_MISMATCH, ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH,
            ErrorCode.BINDING_SPKI_FINGERPRINT_REQUIRED, ErrorCode.BINDING_MODEL_PUBLIC_KEY_MISMATCH, ErrorCode.E2EE_MODEL_PUBLIC_KEY_INVALID, ErrorCode.E2EE_MODEL_PUBLIC_KEY_REQUIRED).map { it.value }.toSet()
        private val OF_THE_ENCLAVE = setOf(ErrorCode.BINDING_COMPOSE_MANAGER_ACTIONS_MISMATCH, ErrorCode.BINDING_COMPOSE_MANAGER_BOOT_MISMATCH,
            ErrorCode.MEASUREMENT_APP_COMPOSE_MRCONFIGID_MISMATCH, ErrorCode.MEASUREMENT_EVENT_LOG_INVALID, ErrorCode.MEASUREMENT_RTMR3_MISMATCH).map { it.value }.toSet()

        private fun fields(details: Map<String, Any?>): List<Field> =
            SHOWN.mapNotNull { name -> details[name]?.let { Field(name, text(it)) } } +
                details.keys.filter { it !in SHOWN }.map { NearFailureText.value(it, NearFailureText.NAME) }.sorted().take(MOST_UNKNOWN).map { Field(it, null) }

        private fun text(value: Any): String {
            fun one(v: Any?): String = when (v) { is String -> v; is Number, is Boolean -> v.toString(); else -> "…" }
            return NearFailureText.value(if (value is List<*>) value.take(10).joinToString(", ", transform = ::one) else one(value))
        }

        /** Only causes whose words are known to be a verifier's or the network's: any other may quote a reply, and is left out. */
        private fun words(cause: Throwable?): String? = when (cause) {
            is VerifierException.Rejected, is VerifierException.InvalidInput -> cause.message
            is VerifierException.Check -> cause.reason
            is IOException -> (TransportStatus.of(cause) as? TransportStatus.Transport)?.name
            else -> null
        }?.let { NearFailureText.clean(it) }?.takeIf { it.isNotEmpty() }

        /** Total over every code, one added upstream included: that one is [Sentence.UNFINISHED], "couldn't check", never a pass. */
        internal fun sentence(e: NearAIException, leg: NearSdk.Leg): Sentence {
            val outcome = NearSdk.outcome(e, leg)
            if (leg == NearSdk.Leg.NVIDIA) return nvidia(e, outcome)
            if (leg == NearSdk.Leg.SEND) return Sentence.UNFINISHED
            when (outcome) {
                NearSdk.Outcome.FETCH -> return if (leg == NearSdk.Leg.GATEWAY) Sentence.GATEWAY_UNREAD else Sentence.LIST_UNREAD
                NearSdk.Outcome.KEY -> return Sentence.KEY_REJECTED
                NearSdk.Outcome.HARD -> return refused(e.code, leg)
                NearSdk.Outcome.PIN_REFUSED, NearSdk.Outcome.TURN -> return Sentence.UNFINISHED
                NearSdk.Outcome.CANT, NearSdk.Outcome.SOFT -> Unit
            }
            return when {
                e.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE -> when (e.details["reason"]) {
                    "body_too_large" -> Sentence.QUOTE_HERE
                    "busy" -> Sentence.INTEL_BUSY
                    else -> Sentence.INTEL_UNREACHABLE
                }
                NearSdk.engineUnavailable(e) -> Sentence.NOT_LOADED
                NearSdk.couldntRun(e) -> Sentence.QUOTE_HERE
                NearSdk.revocationUnchecked(e) -> Sentence.INTEL_REVOCATION
                // near.ai's answer was no report of its gateway's, or named no TLS key
                leg == NearSdk.Leg.GATEWAY && (e.code == ErrorCode.BINDING_SPKI_FINGERPRINT_REQUIRED || e.code == ErrorCode.API_INVALID_RESPONSE) -> Sentence.GATEWAY_UNREAD
                else -> Sentence.UNFINISHED
            }
        }

        private fun refused(code: ErrorCode, leg: NearSdk.Leg): Sentence {
            val quote = code.value.startsWith("quote.") || code.value.startsWith("policy.")
            val bootLog = code == ErrorCode.MEASUREMENT_EVENT_LOG_INVALID || code == ErrorCode.MEASUREMENT_RTMR3_MISMATCH
            return when (leg) {
                NearSdk.Leg.GATEWAY -> when {
                    quote -> Sentence.GATEWAY_QUOTE
                    bootLog -> Sentence.GATEWAY_BOOT_LOG
                    code == ErrorCode.BINDING_NONCE_MISMATCH -> Sentence.NONCE
                    code == ErrorCode.MEASUREMENT_APP_COMPOSE_MRCONFIGID_MISMATCH -> Sentence.CODE
                    else -> Sentence.GATEWAY_CERTIFICATE
                }
                NearSdk.Leg.LISTED -> if (quote) Sentence.LISTED_QUOTE else if (bootLog) Sentence.LISTED_BOOT_LOG else Sentence.LISTED_FAILED
                else -> when {
                    quote -> Sentence.READ_QUOTE
                    code == ErrorCode.BINDING_NONCE_MISMATCH -> Sentence.NONCE
                    code == ErrorCode.BINDING_REPORT_DATA_MISMATCH || code == ErrorCode.BINDING_MODEL_PUBLIC_KEY_MISMATCH -> Sentence.KEY_NOT_BOUND
                    code == ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH -> Sentence.NODE_CERTIFICATE
                    else -> Sentence.CODE_MISMATCH
                }
            }
        }

        private fun nvidia(e: NearAIException, outcome: NearSdk.Outcome): Sentence = when (outcome) {
            NearSdk.Outcome.SOFT -> when {
                (e.details["status"] as? Number)?.toInt() == 429 || e.details["reason"] == "busy" -> Sentence.NVIDIA_BUSY
                NearSdk.unknownNvidiaKey(e) || e.code == ErrorCode.API_INVALID_JSON || e.code == ErrorCode.API_BODY_TOO_LARGE || e.details["reason"] == "invalid" -> Sentence.NVIDIA_UNUSABLE
                else -> Sentence.NVIDIA_UNREACHABLE
            }
            // only NVIDIA's own "no" is about the evidence near.ai sent; a token or an answer that doesn't hold says nothing of it
            NearSdk.Outcome.HARD -> if (e.code == ErrorCode.GPU_ATTESTATION_REJECTED) Sentence.GPU_REFUSED else Sentence.NVIDIA_ANSWER
            else -> if (e.code == ErrorCode.GPU_JWT_VERIFICATION_FAILED) Sentence.NVIDIA_CLOCK else Sentence.UNFINISHED
        }

        internal fun sentence(auth: SnpAuth): Sentence = when (auth) {
            is SnpAuth.Failed -> if (auth.reason == SnpReport.UNKNOWN_CPU) Sentence.AMD_NOT_JUDGED else Sentence.AMD_REFUSED
            is SnpAuth.Unreachable -> Sentence.AMD_UNREACHABLE
            is SnpAuth.Busy -> Sentence.AMD_BUSY
            is SnpAuth.CollateralUnusable -> Sentence.AMD_UNUSABLE
            is SnpAuth.RevocationUnchecked -> Sentence.AMD_REVOCATION
            is SnpAuth.Fault -> if (auth.engineUnavailable) Sentence.NOT_LOADED else Sentence.AMD_HERE
            is SnpAuth.Verified -> Sentence.UNFINISHED
        }
    }
}

/** The iPhone's, one string each. Approved: the maintainer 2026-12-26 ("Use this text"). */
object NearFailureCopy {
    /** The ask's line for an NVIDIA that gave no answer ([ConfidentialSession.checkFailure]). */
    const val NVIDIA_UNREACHABLE = NrasVerification.UNREACHABLE
    const val INTEL_BUSY = "teemoon couldn't check this hardware. Intel's server is busy."
    const val NVIDIA_BUSY = "teemoon couldn't check this GPU. NVIDIA's server is busy."
    const val NVIDIA_UNUSABLE = "teemoon couldn't check NVIDIA's GPU reply."
    const val NVIDIA_ANSWER = "NVIDIA's GPU reply failed teemoon's check."
    const val UNFINISHED = "teemoon couldn't finish this check."
    const val GATEWAY_QUOTE = "near.ai's gateway failed its hardware check."
    /** The key step's title whenever the key isn't proven bound: "key in …" is said only of one that is, and "key not found" only of one looked for. */
    const val KEY_UNPROVEN = "key not confirmed"

    /**
     * A row or step that depends on [home]'s check: the one line in place of its own text. [resolves]: that check is running, or asking again may still
     * end it. [failed]: it has evidence; only then does the line say "failed", and of that check.
     */
    fun depends(home: NearHome, resolves: Boolean, failed: Boolean): String =
        if (resolves) home.waits else "${RowEnd.NOT_CONFIRMED}, because ${if (failed) home.refused else home.unended}."

    /**
     * The key's own line where the key is proven and another check holds the send: never "not confirmed", which is said of the key. [failed]: that check
     * has evidence. [offersSend]: the question over the hold still sends. [probe]: what the direct node's probe refused. DRAFT (2026-12-26).
     */
    fun holds(home: NearHome, resolves: Boolean, failed: Boolean, offersSend: Boolean, probe: NearFailure.Sentence? = null): String {
        if (resolves) return home.waits
        if (!failed) return if (offersSend) "${home.unended}." else "${home.unended}, so nothing is sent."
        val who = when {
            home != NearHome.TLS || probe == null || probe == NearFailure.Sentence.NODE_CERTIFICATE || probe == NearFailure.Sentence.KEY_NOT_BOUND -> home.refused
            probe == NearFailure.Sentence.READ_QUOTE -> "the model node failed its hardware check"
            else -> "the model node failed its check"
        }
        return "$who, so nothing is sent."
    }
    /** Over the ids of Intel's notices, under a quote that passed. */
    const val NOTICES = "Intel's notices for this hardware"
}

/**
 * The mark on an SDK error teemoon raised itself, with a code of the SDK's so the outcome table reads both alike. Its message is the one the
 * error has without a cause.
 */
internal class TeemoonsRule(code: ErrorCode) : Exception("nearai: $code")

internal fun teemoonsRule(code: ErrorCode, details: Map<String, Any?> = emptyMap()) = NearAIException(code, details, cause = TeemoonsRule(code))

/** Makes a text that may come from a server safe to show and to copy. Every text of a [NearFailure] goes through [clean]. */
object NearFailureText {
    const val NAME = 80
    const val VALUE = 120
    const val WORDS = 300
    /** Read no further than this: what follows is past every limit. */
    private const val READ = 4000
    private const val HIDDEN = "[hidden]"
    /** No script stacks more than this on one letter; a server's text could, over the lines around it. */
    private const val MARKS = 4
    /** The middle dot between two details, and what looks like it. */
    private const val SEPARATORS = "\u00B7\u0387\u1427\u2022\u2027\u2219\u22C5\u2E31\u30FB\uFF65"

    /** A detail's value or its name: [clean], and never the mark that separates two details, so one can't read as two. */
    fun value(text: String, limit: Int = VALUE): String =
        clean(text, limit).split(*SEPARATORS.toCharArray()).map { it.trim(' ') }.filter { it.isNotEmpty() }.joinToString(", ")

    /**
     * One line of at most [limit] characters: no control, bidirectional or invisible character, and nothing that looks like a key. Kept the
     * same as the iPhone's, code point by code point (conformance/vendor/sdkerrors.json `clean`).
     */
    fun clean(text: String, limit: Int = WORDS): String {
        val line = StringBuilder()
        var i = 0; var read = 0; var marks = MARKS   // no letter yet: nothing for a mark to stand on
        while (i < text.length && read < READ) {
            val c = text.codePointAt(i); i += Character.charCount(c); read++
            when (Character.getType(c).toByte()) {
                Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SPACE_SEPARATOR -> { marks = MARKS; if (!line.endsWith(' ')) line.append(' ') }
                Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED -> Unit
                Character.NON_SPACING_MARK, Character.ENCLOSING_MARK -> if (marks++ < MARKS) line.appendCodePoint(c)
                Character.COMBINING_SPACING_MARK -> line.appendCodePoint(c)
                else -> { marks = 0; line.appendCodePoint(c) }
            }
        }
        var out = line.toString()
        for ((pattern, kept) in SECRETS) out = pattern.replace(out) { m -> (if (kept) m.groupValues[1] + " " else "") + HIDDEN }
        out = out.trim(' ')
        if (out.codePointCount(0, out.length) <= limit) return out
        return out.substring(0, out.offsetByCodePoints(0, limit - 1)) + "…"
    }

    /** With whether the name before the secret stays. A name starts after anything but an ASCII letter or digit, so access_token counts. */
    private val SECRETS = listOf(
        Regex("(?i)(?<![A-Za-z0-9])(bearer|basic) +[^ \"',;]+") to true,
        Regex("eyJ[A-Za-z0-9_-]{8,}[A-Za-z0-9_.-]*") to false,
        Regex("(?i)(?<![A-Za-z0-9])(sk|pk|rk|key|nvapi)-[A-Za-z0-9_-]{8,}") to false,
        Regex("(?i)(?<![A-Za-z0-9])(authorization|api[-_]?key|x-api-key|token|secret|password)[\"']? *[:=] *[\"']?[^ \"',;]+") to true,
    )
}

/** The expert view's sections, each with the errors its own check raised: every error in exactly one (conformance/vendor/sdkerrors.json, `homes`). */
enum class NearHome(/** What a step that depends on it calls its check. */ val check: String, /** What such a step says once that check found evidence. */ val refused: String,
                    /** The link's words to it. */ val title: String) {
    TARGET("the model's key", "near.ai's list failed its check", "public key"),
    KEY("the key check", "the key failed its check", "key check"),
    INTEL("Intel's hardware check", "the hardware failed Intel's check", "genuine hardware"),
    AMD("AMD's hardware check", "the hardware failed AMD's check", "genuine hardware"),
    GPU("NVIDIA's GPU check", "the GPU failed NVIDIA's check", "genuine hardware"),
    MODEL_ENCLAVE("the model enclave's check", "the model enclave failed its check", "known code"),
    GATEWAY_ENCLAVE("the gateway enclave's check", "the gateway enclave failed its check", "known code"),
    TLS("the model node's certificate check", "the model node's certificate failed its check", "model node's tls key");

    val waits: String get() = "waiting for $check."
    internal val unended: String get() = "${if (this == TARGET) "the check of near.ai's list" else check} didn't finish"
}

/** Which report or request a failure is about. */
sealed interface NearReportPlace {
    data object Gateway : NearReportPlace
    data object List : NearReportPlace
    /** The n-th machine of near.ai's list for the model, from 1. */
    data class Machine(val n: Int) : NearReportPlace
    /** The direct host's own report, its compose manager's quote, and teemoon's TLS probe of it. */
    data object Node : NearReportPlace
    data object NodeManager : NearReportPlace
    data object Probe : NearReportPlace
}

/** One failure as a row of the expert view shows it: machines that failed alike are one entry with a count. */
data class NearFailureEntry(val failure: NearFailure, /** "model machine 2 of 5 · 4 passed" */ val place: String, /** Which report it is about. */ val at: NearReportPlace = NearReportPlace.Machine(0),
                            /** Every machine of near.ai's list it is about, from 1. */ val machines: List<Int> = emptyList()) {
    val home: NearHome get() = failure.home(at)

    /** The value pill: the SDK's code as it is, never for a rule of teemoon's. */
    val pill: String get() = if (failure.isTeemoons) TEEMOONS else failure.code ?: TEEMOONS

    /** The small text under the pill. */
    val detail: String
        get() {
            val parts = ArrayList<String>()
            if (failure.isTeemoons) failure.code?.let(parts::add)
            failure.fields.mapTo(parts) { "${it.name} ${it.value ?: NOT_SHOWN}" }
            failure.isRetryable?.let { parts += "retryable ${if (it) "yes" else "no"}" }
            // a verifier's words stand under their label, as they are copied: they can't pass for teemoon's
            return listOf(place, parts.joinToString(" · "), failure.words?.let { if (failure.isTeemoons) it else "words: $it" }.orEmpty()).filter { it.isNotEmpty() }.joinToString("\n")
        }

    /** What the pill's copy button yields: the whole error. */
    val copied: String
        get() = buildList {
            add(failure.code ?: TEEMOONS); add("from: ${if (failure.isTeemoons) TEEMOONS else "near.ai's sdk"}")
            if (place.isNotEmpty()) add("report: $place")
            failure.fields.forEach { add("${it.name}: ${it.value ?: NOT_SHOWN}") }
            failure.isRetryable?.let { add("retryable: ${if (it) "yes" else "no"}") }
            failure.words?.let { add("words: $it") }
        }.joinToString("\n")

    companion object {
        /** The one that says how a row or a card reads: the first that is evidence, else the first. Null: there is none. */
        fun deciding(entries: List<NearFailureEntry>): NearFailure? = (entries.firstOrNull { !it.failure.isUnfinished } ?: entries.firstOrNull())?.failure

        const val TEEMOONS = "teemoon's own check"
        /** A detail this build has no rule for. */
        private const val NOT_SHOWN = "(not shown)"

        /**
         * [found] in order, machines that failed alike as one entry. [of]: how many machines near.ai lists. [passed]: how many of them passed
         * this check; null while some are still out.
         */
        fun entries(found: List<Pair<NearReportPlace, NearFailure>>, of: Int, passed: Int?): List<NearFailureEntry> {
            class Group(val failure: NearFailure, val place: NearReportPlace, val numbers: ArrayList<Int> = ArrayList())
            val out = ArrayList<Group>()
            for ((place, failure) in found) {
                if (place !is NearReportPlace.Machine) { if (out.none { it.place == place && it.failure == failure }) out += Group(failure, place); continue }
                val alike = out.firstOrNull { it.numbers.isNotEmpty() && it.failure.alike(failure) }
                if (alike == null) out += Group(failure, place, arrayListOf(place.n)) else if (place.n !in alike.numbers) alike.numbers += place.n
            }
            return out.map { NearFailureEntry(it.failure, words(it.place, it.numbers, of, passed), it.place, it.numbers.sorted()) }
        }

        private fun words(place: NearReportPlace, numbers: List<Int>, machines: Int, passed: Int?): String = when (place) {
            NearReportPlace.Gateway -> "near.ai's gateway"
            NearReportPlace.List -> "near.ai's list of machines"
            NearReportPlace.Node -> "model node"
            NearReportPlace.NodeManager -> "model node's compose manager"
            NearReportPlace.Probe -> "teemoon's probe of the model node"
            is NearReportPlace.Machine -> (if (numbers.size == 1) "model machine ${numbers[0]} of $machines"
                else "${numbers.size} of $machines model machines (${numbers.sorted().joinToString(", ")})") + (passed?.let { " · $it passed" } ?: "")
        }
    }
}

/** One of Intel's notices on a report that passed. [url]: Intel's own page; null when the id is not shaped like one of Intel's: it is text then, never a link. */
data class IntelNotice(val id: String, val url: String?) {
    companion object {
        private val INTELS = Regex("INTEL-SA-[0-9]{1,8}")

        fun of(raw: String) = IntelNotice(NearFailureText.clean(raw, 40),
            if (INTELS.matches(raw)) "https://www.intel.com/content/www/us/en/security-center/advisory/${raw.lowercase(java.util.Locale.ROOT)}.html" else null)

        /** Each id once, in order. */
        fun notices(ids: List<String>): List<IntelNotice> = ids.take(200).map(::of).filter { it.id.isNotEmpty() }.distinct().sortedBy { it.id }
    }
}

/**
 * What near.ai's SDK last said of each piece of evidence that is checked by itself, and of near.ai's two answers, for the trust page. In
 * memory. A check that passes takes its entry away. Display only: nothing that decides a send may read it.
 */
class NearFailureLog {
    sealed interface Subject {
        /** near.ai's address, and the model whose list was asked for. */
        data class Gateway(val base: String) : Subject
        data class ListOf(val base: String, val model: String) : Subject
        /** An Intel quote or an AMD attestation, lowercase hex. */
        data class Evidence(val hex: String) : Subject
        /** GPU evidence, as served. */
        data class Gpu(val payload: String) : Subject
        /** The host teemoon's TLS probe asked. */
        data class Probe(val host: String) : Subject
    }

    private class Noted(val failures: List<NearFailure>, val notices: List<String>)
    // insertion order is age: a note put again is the youngest
    private val noted = LinkedHashMap<Subject, Noted>()

    fun failures(subject: Subject): List<NearFailure> = synchronized(noted) { noted[subject]?.failures.orEmpty() }
    /** Intel's notices on a quote that passed. */
    fun notices(subject: Subject): List<String> = synchronized(noted) { noted[subject]?.notices.orEmpty() }

    fun note(subject: Subject, failures: List<NearFailure>, notices: List<String> = emptyList()): Unit = synchronized(noted) {
        noted.remove(subject)
        if (failures.isEmpty() && notices.isEmpty()) return
        noted[subject] = Noted(failures, notices)
        if (noted.size > LIMIT) noted.remove(noted.keys.first())
    }

    companion object {
        /** Eight machines, their GPUs and a gateway, for a dozen fetches. */
        const val LIMIT = 256
        fun evidence(hex: String) = Subject.Evidence(hex.trim().lowercase(java.util.Locale.ROOT).removePrefix("0x"))
    }
}
