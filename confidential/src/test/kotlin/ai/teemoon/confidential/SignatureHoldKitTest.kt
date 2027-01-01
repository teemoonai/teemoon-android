// A wrong reply signature holds its place. The states are conformance/vendor/signaturehold.json, kept in teemoon-ios.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SignatureHoldKitTest {
    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/signaturehold.json")!!.reader().readText()).jsonObject
    private fun JsonObject.s(k: String) = this[k]?.takeIf { it !== JsonNull }?.jsonPrimitive?.content
    private fun rows(k: String) = kit.getValue(k).jsonArray.map { it.jsonObject }
    private val model = "m"

    private fun unverified(reason: ResponseVerification.UnverifiedReason) = ResponseVerification.Unverified(reason)
    private fun verdict(differs: String) = when (differs) {
        "request", "response" -> unverified(ResponseVerification.UnverifiedReason.ContentMismatch("signed $differs hash does not match observed content"))
        "both" -> unverified(ResponseVerification.UnverifiedReason.ContentMismatch("signed request and response hash does not match observed content"))
        "prefix" -> unverified(ResponseVerification.UnverifiedReason.ContentMismatch("signed text has the wrong prefix for a gateway signature"))
        "signer" -> unverified(ResponseVerification.UnverifiedReason.SignatureMismatch("a key", "0x11"))
        else -> unverified(ResponseVerification.UnverifiedReason.SignatureMismatch("a key", "signature.invalid"))
    }
    private fun signer(name: String?) = when (name) { "gateway" -> SignatureHold.Signer.GATEWAY; "enclave" -> SignatureHold.Signer.ENCLAVE; else -> null }

    @Test fun theSharedStates() {
        val wrong = ArrayList<String>()
        for (c in rows("cases")) {
            val holds = SignatureHolds(); var released: Int? = null
            c.getValue("steps").jsonArray.map { it.jsonObject }.forEachIndexed { n, step ->
                val where = "${c.s("name")}, step $n ${step.s("do")}"
                when (step.s("do")) {
                    "wrong" -> {
                        val cause = SignatureHold.Cause.entries.single { it.kit == step.s("cause") }
                        val differs = mapOf("questionDiffers" to "request", "replyDiffers" to "response", "bothDiffer" to "both", "wrongSigner" to "signer", "badSignature" to "signature")
                        holds.note(verdict(differs.getValue(cause.kit)), model, holds.wrongs(model), signer(step.s("signer")))
                    }
                    "checkStarted" -> holds.checkStarted(model)
                    "checkEnded" -> holds.checkEnded(model, SignatureHold.Check.entries.single { it.kit == step.s("result") })
                    "release" -> { holds.release(model); released = holds.takeRelease(model) ?: released }
                    "verified" -> holds.note(if (step.s("by") == "gateway") unverified(ResponseVerification.UnverifiedReason.GatewayTrustOnly("g")) else ResponseVerification.Verified("a"),
                        model, holds.wrongs(model) - if (step.s("sent") == "before") 1 else 0)
                    "silent" -> holds.note(unverified(ResponseVerification.UnverifiedReason.SignatureUnavailable), model, holds.wrongs(model))
                    "request" -> {
                        val admitted = holds.admits(model, released.takeIf { step.s("ticket") == "released" })
                        if (admitted != step.getValue("admitted").jsonPrimitive.boolean) wrong += "$where: admitted $admitted"
                    }
                    else -> wrong += "$where: unknown step"
                }
                val replies = holds.hold(model)?.replies ?: 0
                if (replies != step.getValue("replies").jsonPrimitive.int) wrong += "$where: $replies replies"
                val phase = holds.hold(model)?.phase?.kit ?: "clear"
                if (phase != step.s("phase")) wrong += "$where: $phase, not ${step.s("phase")}"
            }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun whatDifferedAndWhatTheCheckSays() {
        for (c in rows("causes")) assertEquals(c.s("differs"), c.s("cause"), SignatureHold.cause(verdict(c.s("differs")!!))?.kit)
        fun JsonObject.b(k: String) = getValue(k).jsonPrimitive.boolean
        for (c in rows("checks")) assertEquals("$c", c.s("result"),
            SignatureHold.check(c.b("askedAfter"), c.b("fetchFailed"), c.b("hardFailure"), c.b("pending"),
                TrustSendPolicy.valueOf(c.s("policy")!!.uppercase()), c.b("sealable")).kit)
        assertNull(SignatureHold.cause(unverified(ResponseVerification.UnverifiedReason.SignatureUnavailable)))
        assertNull(SignatureHold.cause(unverified(ResponseVerification.UnverifiedReason.Unreadable("api.invalid_response"))))
        assertNull(SignatureHold.cause(unverified(ResponseVerification.UnverifiedReason.SignerUnattested("a"))))
    }

    /** A failure that claims to be the gateway's needs the enclave's once an enclave has signed for the model. */
    @Test fun aRelabelledFailureDoesNotLowerTheBarWhereEnclavesHaveSigned() {
        val gateway = unverified(ResponseVerification.UnverifiedReason.GatewayTrustOnly("g")); val enclave = ResponseVerification.Verified("a")
        fun after(before: ResponseVerification?, clearedBy: ResponseVerification): String {
            val holds = SignatureHolds()
            before?.let { holds.note(it, model, 0) }
            holds.note(verdict("response"), model, 0, SignatureHold.Signer.GATEWAY)
            holds.checkStarted(model); holds.checkEnded(model, SignatureHold.Check.PASSED)
            holds.note(clearedBy, model, holds.wrongs(model))
            return holds.hold(model)?.phase?.kit ?: "clear"
        }
        assertEquals("an enclave signed earlier: the gateway's can't clear", "passed", after(enclave, gateway))
        assertEquals("the enclave's does", "clear", after(enclave, enclave))
        assertEquals("only the gateway has signed here", "clear", after(gateway, gateway))
        assertEquals("nothing verified yet: the failed one's claimed kind", "clear", after(null, gateway))
        // a gateway signature after an enclave's does not lower it again
        val holds = SignatureHolds()
        holds.note(enclave, model, 0); holds.note(gateway, model, 0); holds.note(verdict("response"), model, 0, SignatureHold.Signer.GATEWAY)
        holds.checkStarted(model); holds.checkEnded(model, SignatureHold.Check.PASSED); holds.note(gateway, model, holds.wrongs(model))
        assertEquals(SignatureHold.Phase.PASSED, holds.hold(model)?.phase)
    }

    @Test fun aPlaceIsTheModelInWhateverCaseItIsTyped() {
        for (c in rows("places")) {
            val holds = SignatureHolds()
            holds.note(verdict("response"), c.s("first")!!, 0)
            assertEquals(c.s("name"), c.getValue("same").jsonPrimitive.boolean, holds.hold(c.s("second")!!) != null)
        }
    }

    @Test fun whoseSignatureAFailedOneClaimsToBe() {
        for (c in rows("claimed")) {
            val text = List(c.getValue("parts").jsonPrimitive.int) { "x" }.joinToString(":")
            val signature = TEEMessageSignature(text, "00", "a", "ecdsa", c.s("kind"))
            assertEquals("$c", signer(c.s("signer")), SignatureHold.Signer.claimed(signature))
        }
    }

    @Test fun theWordsAreTheSharedOnes() {
        val words = kit.getValue("words").jsonObject
        assertEquals(words.s("title"), SignatureHoldCopy.TITLE); assertEquals(words.s("why"), SignatureHoldCopy.WHY)
        assertEquals(words.s("lock"), SignatureHoldCopy.LOCK); assertEquals(words.s("refused"), SignatureHoldCopy.REFUSED)
        assertEquals(words.s("stopped"), SignatureHoldCopy.STOPPED)
        val causes = words.getValue("cause").jsonObject
        assertEquals(SignatureHold.Cause.entries.map { it.kit }.toSet(), causes.keys)
        for (c in SignatureHold.Cause.entries) assertEquals(causes.s(c.kit)!!.replace("{device}", "phone"), SignatureHoldCopy.cause(c))
        val states = words.getValue("state").jsonObject
        assertEquals(SignatureHold.Phase.entries.map { it.kit }.toSet() - "due", states.keys)
        for (p in SignatureHold.Phase.entries) assertEquals(states.s(if (p == SignatureHold.Phase.DUE) "checking" else p.kit), SignatureHoldCopy.state(p))
        assertEquals(mapOf("send" to SignatureHoldCopy.SEND, "dontSend" to SignatureHoldCopy.DONT_SEND, "checkAgain" to SignatureHoldCopy.CHECK_AGAIN,
            "changeModel" to SignatureHoldCopy.CHANGE_MODEL), words.getValue("button").jsonObject.mapValues { it.value.jsonPrimitive.content })
    }

    @Test fun thePagesCountOfRepliesIsSaidInTheSharedWords() {
        val replies = kit.getValue("words").jsonObject.getValue("replies").jsonObject
        assertEquals(replies.s("one"), TrustVerdict.repliesDidNotCheckOut(1))
        assertEquals(replies.s("many")!!.replace("{count}", "3"), TrustVerdict.repliesDidNotCheckOut(3))
        val detail = kit.getValue("words").jsonObject.getValue("repliesDetail").jsonObject
        assertEquals(detail.s("one")!!.replace("{model}", "a-model"), KeyCustodyCopy.replySignatureFailed("a-model"))
        for (n in listOf(2, 5)) assertEquals(detail.s("many")!!.replace("{model}", "a-model"), KeyCustodyCopy.replySignatureFailed("a-model", n))
    }

    @Test fun theCardsParagraphsAreInTheSharedOrder() {
        val card = kit.getValue("words").jsonObject.getValue("card").jsonObject
        assertEquals(listOf("state", "cause", "why"), card.getValue("order").jsonArray.map { it.jsonPrimitive.content })
        val separator = card.s("separator")!!
        val whyIn = card.getValue("whyIn").jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(whyIn, (SignatureHoldCopy.PHASES_WITH_WHY - SignatureHold.Phase.DUE).map { it.kit }.toSet())
        for (phase in SignatureHold.Phase.entries) {
            val hold = SignatureHold(phase, SignatureHold.Cause.REPLY_DIFFERS)
            assertEquals("$phase", listOfNotNull(SignatureHoldCopy.cause(hold.cause), SignatureHoldCopy.WHY.takeIf { phase in SignatureHoldCopy.PHASES_WITH_WHY })
                .joinToString(separator), SignatureHoldCopy.detail(hold))
        }
    }
}
