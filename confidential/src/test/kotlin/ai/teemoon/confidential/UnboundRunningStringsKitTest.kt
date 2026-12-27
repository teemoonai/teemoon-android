//  round 4: the DRAFT wording against iOS's string catalog (conformance/vendor/strings.json, kit class strings 0.1.0 at the iOS repo, an earlier commit).
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * protects: one unbound-log rule on both platforms (the ), round 4 (the review's brief: "Wording comes from the single framing
 * value, using the DRAFT lines in strings.json"). Every line Android shows for an unconfirmed, checking, known or too-large state is, word
 * for word, a string of iOS's catalog under the id named here. The maintainer sets the final wording: when iOS's catalog changes, this test is what
 * says Android's copy is behind.
 */
class UnboundRunningStringsKitTest {
    private val strings = Json.parseToJsonElement(javaClass.getResourceAsStream("/strings.json")!!.reader().readText()).jsonObject
        .getValue("strings").jsonArray.map { it.jsonObject }.associate { it.getValue("id").jsonPrimitive.content to it.getValue("english").jsonPrimitive.content }

    @Test fun everyDraftLineIsIOSsStringOfTheSameId() {
        val t = TrustScopeText.UnboundRunning
        val ours = mapOf(
            "trust.trust_scope_text.running_mismatch_unsigned_banner" to t.REASON,
            "trust.e2ee_send_choice.unconfirmed_title" to t.ASK_TITLE,
            "trust.e2ee_send_choice.still_checking_title" to t.CHECKING_TITLE,
            "trust.trust_verdict.hero_subtitle.retry_verification_check_again" to t.HERO_TAIL,
            "trust.trust_verdict.hero_subtitle.try_again_moment" to t.CHECKING_HERO_TAIL,
            "trust.trust_scope_text.file_mismatch_unconfirmed" to t.FILE_MISMATCH_UNCONFIRMED,
            "trust.trust_scope_text.file_mismatch_checking" to t.FILE_MISMATCH_CHECKING,
            "trust.trust_scope_text.recipe_known_mismatch" to t.RECIPE_KNOWN_MISMATCH,
            "trust.trust_scope_text.recipe_too_large" to t.RECIPE_TOO_LARGE,
            "trust.trust_scope_text.file_mismatch" to TrustScopeText.FILE_MISMATCH,
            "chat.chat_view_model.post_prepare_refusal.verification_still_running_nothing" to t.CHECKING_POST_PREPARE_REFUSAL,
            "trust.trust_verdict.hero_title.sending_blocked" to "sending blocked",
            "trust.e2ee_send_choice.blocked_caption" to TrustVerdict.HARD_BLOCK_CAPTION,
        )
        val wrong = ours.filter { (id, text) -> strings[id] != text }.map { (id, text) -> "$id: ours \"$text\", iOS \"${strings[id]}\"" }
        assertTrue("${wrong.size} lines differ from iOS's catalog:\n" + wrong.joinToString("\n"), wrong.isEmpty())
        // the two bodies iOS builds around the reason line ("{arg} …"), and the lines whose id is not a fixed one, by their text
        assertEquals(strings.getValue("trust.e2ee_send_choice.unconfirmed_message").replace("{arg}", t.REASON), t.ASK_MESSAGE)
        assertEquals(strings.getValue("trust.e2ee_send_choice.checking_message").replace("{arg}", t.CHECKING_REASON), t.CHECKING_MESSAGE)
        for (text in listOf(t.CHECKING_REASON, t.POST_PREPARE_REFUSAL)) assertTrue("not a string of iOS's catalog: $text", text in strings.values)
        // no checking text says the log isn't confirmed, or that it is signed (kit sendgate 0.9.11)
        for (text in listOf(t.CHECKING_REASON, t.CHECKING_TITLE, t.CHECKING_MESSAGE, t.CHECKING_HERO_TAIL, t.FILE_MISMATCH_CHECKING, t.CHECKING_POST_PREPARE_REFUSAL))
            assertTrue(text, !text.contains("isn't confirmed") && !text.contains("signed"))
        // the hero's title is the same under all three framings
        for (f in BlockFraming.entries) assertEquals("$f", "sending blocked", TrustVerdict.make(TrustVerdict.Input(attestationState = AttestationState.DEGRADED,
            requiresConfirmation = true, degradeIsHardFailure = true, e2eeDegradedReason = t.REASON, blockFraming = f)).heroTitle)
    }
}
