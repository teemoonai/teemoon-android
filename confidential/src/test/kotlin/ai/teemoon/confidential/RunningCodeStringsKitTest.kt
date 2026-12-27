// the lock page's words about a guest system and its running code (2026-12-24), against iOS's string catalog (conformance/vendor/strings.json)
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** protects: both apps say the same of what an enclave runs, and no more than was proven. The words are drafts: when iOS's catalog changes, this says Android's copy is behind. */
class RunningCodeStringsKitTest {
    @Test fun everyLineIsTheIphonesOfTheSameId() {
        val strings = Json.parseToJsonElement(javaClass.getResourceAsStream("/strings.json")!!.reader().readText()).jsonObject
            .getValue("strings").jsonArray.map { it.jsonObject }.associate { it.getValue("id").jsonPrimitive.content to it.getValue("english").jsonPrimitive.content }
        val ours = mapOf(
            "trust.guest_os_draft_copy.dstack_name" to GuestOSDraftCopy.DSTACK_NAME,
            "trust.guest_os_draft_copy.dstack_note" to GuestOSDraftCopy.DSTACK_NOTE,
            "trust.guest_os_draft_copy.dstack_recomputed" to GuestOSDraftCopy.DSTACK_RECOMPUTED,
            "trust.guest_os_draft_copy.near_ai_note" to GuestOSDraftCopy.NEAR_AI_NOTE,
            "trust.guest_os_draft_copy.near_ai_recomputed" to GuestOSDraftCopy.NEAR_AI_RECOMPUTED,
            "trust.guest_os_draft_copy.recorded_match" to GuestOSDraftCopy.RECORDED_MATCH,
            "trust.guest_os_draft_copy.sees_memory" to GuestOSDraftCopy.SEES_MEMORY,
            "trust.guest_os_draft_copy.unmatched_caution" to GuestOSDraftCopy.UNMATCHED_CAUTION,
            "trust.guest_os_draft_copy.unmatched_name" to GuestOSDraftCopy.UNMATCHED_NAME,
            "trust.guest_os_draft_copy.unmatched_note" to GuestOSDraftCopy.UNMATCHED_NOTE,
            "trust.guest_os_draft_copy.unmatched_recomputed" to GuestOSDraftCopy.UNMATCHED_RECOMPUTED,
            "trust.running_code_draft_copy.binding" to RunningCodeDraftCopy.BINDING,
            "trust.running_code_draft_copy.binding_amd" to RunningCodeDraftCopy.BINDING_AMD,
            "trust.running_code_draft_copy.binding_with_script" to RunningCodeDraftCopy.BINDING_WITH_SCRIPT,
            "trust.running_code_draft_copy.caption" to RunningCodeDraftCopy.caption("{model}"),
            "trust.running_code_draft_copy.checking" to RunningCodeDraftCopy.checking("{model}"),
            "trust.running_code_draft_copy.claim" to RunningCodeDraftCopy.CLAIM,
            "trust.running_code_draft_copy.claim_title" to RunningCodeDraftCopy.claimTitle("{model}"),
            "trust.running_code_draft_copy.claim_with_script" to RunningCodeDraftCopy.CLAIM_WITH_SCRIPT,
            "trust.running_code_draft_copy.manifest_committed" to RunningCodeDraftCopy.MANIFEST_COMMITTED,
            "trust.running_code_draft_copy.manifest_differs" to RunningCodeDraftCopy.MANIFEST_DIFFERS,
            "trust.running_code_draft_copy.model_proof" to RunningCodeDraftCopy.MODEL_PROOF,
            "trust.running_code_draft_copy.recipe_detail" to RunningCodeDraftCopy.RECIPE_DETAIL,
            "trust.running_code_draft_copy.recipe_title" to RunningCodeDraftCopy.recipeTitle("{model}"),
            "trust.trust_scope_text.boot_log_measured" to TrustScopeText.BOOT_LOG_MEASURED,
            "trust.trust_scope_text.boot_log_measured_detail" to TrustScopeText.BOOT_LOG_MEASURED_DETAIL,
            "trust.trust_scope_text.os_image_in_quote_suffix" to TrustScopeText.OS_IMAGE_IN_QUOTE_SUFFIX,
        )
        assertEquals("a line of the catalog that nobody holds", strings.keys.filter { it.startsWith("trust.guest_os_draft_copy.") || it.startsWith("trust.running_code_draft_copy.") }.toSet() - ours.keys, emptySet<String>())
        for ((id, text) in ours) assertEquals(id, strings[id], text)
    }
}
