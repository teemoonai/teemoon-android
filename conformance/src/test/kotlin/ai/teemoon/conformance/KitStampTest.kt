package ai.teemoon.conformance

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File

/**
 * §13.6: the kit stamp, the ports-map baseline and the followed tag fold into
 * one ref. Every vendored class must carry the kitVersion ports.json pins, and
 * every class the port consumes must be present — a missing file is a module
 * certifying itself.
 */
class KitStampTest {
    /**
     * 1.1.2: sendgate.json is 0.9.1 (iOS: sendRefetchRule names both places, 2 composer vectors), 0.9.0 before it (iOS: sendRefetchRule and 6 sendRefetch vectors; iOS ConformanceVectors pins
     * sendgate 0.9.0 there). Before it 0.8.0 (iOS, vendored at 7712cffe: nearFetch, the vectors' ask fixKey, keyRejectedRule; iOS ConformanceVectors
     * pins sendgate 0.8.0 there). Before it 0.7.1 (iOS, prose 1fc1a2d8: reason lines only — the approved listed-failed, not-listed and boot-record-missing lines;
     * policies and alerts unchanged). Before it 0.7.0 (iOS; the per-listed-enclave gate, listedStates, landsAfterSend). Before it the class carried the pin's
     * stamp by no test: the stamp 0.6.8 was held only by the file, so a vendored copy could drift under an unchanged number.
     * iOS ConformanceVectors.kitVersionByClass (iOS v1.3.0; sendgate 0.7.1; incidentwarning 0.5.0 from d07ab85a (0.4.0 from 6cb3a478, 0.3.0 from 2c387349), exposurescope 0.3.0 from 3c42c4d8 (0.1.0 from fb1c822b), exposure 0.4.0 from 481d661c (0.3.0 from 02009780, 0.2.0 before); before that 1ba8d236, rowtitle 0.1.0, and e4546ef1): "A file whose bytes change gets its own bump, so a vendored
     * copy can't drift under an unchanged number." A class named here carries its own stamp; the rest carry the pin.
     * sendgate 0.9.15: iOS's, byte for byte (2026-12-24; conformance/VENDOR.md): endedAskRule, and outage/nvidia-nras spells its ask out. No policy changes.
     * Before it sendgate 0.9.13: iOS's own cut for 1.2.2, byte for byte (conformance/VENDOR.md; sha256 0e1fb0d8…badcc, held below; iOS port pending (1.2.2)): the 1.2.2
     * lines in one file as iOS merged them. Against the copy assembled here: the SEV-SNP rows under `snp` with `snpRule` (first proposed as 0.9.8 in their own file), iOS's round 5 of
     * (49 unboundCases rows: logAbsent, switchedAwayAndBack, noRecord, the two tier-downgrade rows as `ask: cannotRecheck`; unboundReasonLines.cannotRecheck; the three
     * `relaunched` rows gone), and rule strings that say "the maintainer". Held by confidential SendGateRuleTest, SnpKitTest and app SendGateChoicesKitTest.
     * Before it, the same day, a sendgate 0.9.13 assembled here and provisional (sha256 a3436399…3408), which iOS's file replaced: 0.9.12 plus what iOS's cut (its own 0.9.8; iOS port pending (1.2.2)) adds to 0.9.7,
     * lockScopeRule's closing paragraph and the two reply-mismatch rows with `reverified` and `mismatchesAfter` (27 lockScope rows). Held by app LockScopeKitTest.
     * Before it sendgate 0.9.12: assembled here (sha256 6dbe3176…7ab9): the two 1.2.2 lines in one file, 0.9.11 plus the two vectors and
     * the readNodeRule sentence of iOS's cut. Nothing of either side is dropped; iOS's own cut of the same merge replaces it.
     * Before it, on the integration line, sendgate 0.9.9: iOS's own cut (sha256 62025ca6…e089, iOS port pending (1.2.2)): 0.9.7 below plus the vectors: readNodeRule's
     * gpuLegFailure sentence, the vectors outage/read-node-rejected-4xx and outage/read-node-misrouted. It replaced the copy assembled here on 2026-12-17,
     * which differed in one label of readNodeRule (the maintainer's call, 2026-12-17: iOS's file wins).
     * Beside it, on the line, sendgate 0.9.11: the iOS repo, an earlier commit ( round 4, 2026-12-16, after the round 3 audits): 45 unboundCases rows (a relaunch, the two ways a known
     * mismatch ends and the binding each needs, rows past the 10-source cap, a recipe too large to check, the tier-downgrade ask outranked, a failed enclave list) and the line
     * unboundReasonLines.recipeTooLarge. strings 0.1.0: iOS's string catalog at d484bce2, vendored for the DRAFT lines of this rule (confidential UnboundRunningStringsKitTest); its own stamp.
     * Before it sendgate 0.9.10: the iOS repo, an earlier commit ( round 3, 2026-12-16, after the iOS and Android audits): unboundCasesRule, unboundReasonLines
     * and the 34 unboundCases rows (the rule cell by cell: the block's wording on every surface, a known mismatch across a refresh), reasonLine on evidence/model-recipe-hash, and the two
     * unconfirmed reason lines end "sending is blocked." Held by confidential SendGateRuleTest and UnboundRunningGateTest, app SendGateChoicesKitTest.
     * Before it sendgate 0.9.9: the iOS repo, an earlier commit (2026-12-16; 0.9.8 is reserved by a later change and was never vendored here): unboundRunningRule and the seven
     * unbound/ vectors (a running file that doesn't hash to what an unbound action log pins blocks, with the unconfirmed reason and ask), and evidence/compose-file-hash's reasonLine.
     * Held by confidential SendGateRuleTest and UnboundRunningGateTest, app SendGateChoicesKitTest.
     * Before it sendgate 0.9.7: iOS (1.2.1 audit FIX 2): the lockScope pair untraceable-path (chatPath "untraceable": a record the walk never runs on is judged as ambiguous). 0.9.6 (iOS, never vendored
     * here on its own): lockScopeRule, lockNode and 22 lockScope rows (a warning colour reaches the lock only for a condition that names this chat's route). Held by app LockScopeKitTest.
     * exposurescope 0.3.1: iOS: ambiguousCopy is final and ends "may apply" (the maintainer 2026-12-16).
     * Before it sendgate 0.9.5: iOS: the vector outage/read-node-unreached, the listed-state row the-read-node-unreached, readNodeRule.
     * Before it 0.9.4: iOS's kit: encryptionVersionRule and 3 encryptionVersion rows, no v4-to-v3 fallback; the maintainer 2026-12-08, "Remove the fallback (Recommended)").
     * Before it 0.9.3: iOS's kit, spec 74ac5568: the no-key ask's choices, the model leg's modelNameRule). Before it 0.9.2 and tls 0.7.2: iOS ConformanceVectors.kitVersionByClass (iOS v1.3.0) / 6d21c052 (the 1.2.0 gateway pin; sendgate re-cut at 6d21c052).
     * chattitles 0.2.1: iOS's conformance/chattitles.json (the chat-title rules, docs/CHAT_TITLES.md; sha256 84a8b041…ff03), its own stamp: maxTokens 1024 (2026-12-26). Before it 0.2.0 (owed, owe; never vendored here) and 0.1.0.
     * chatfilter 0.2.0: iOS (release/1.1.2) conformance/chatfilter.json (filter and expected link, emptyResult, exposed-not-nearai-user, cases 6-8, the exposureShown table; sha256 ab666a0d…fa02f), vendored whole; 0.1.0 was never vendored here (ChatFilterTest ran from the kit proposal).
     * designtokens 0.2.8: iOS (fix/kit-ink-rows, merged into release/1.1.2 as 99a4ed54) conformance/design/tokens.json: the six later standers' character.ink is their art's outline rows (blue 0.18…0.92, mono 0.10…0.94, coconut can 0.26…0.90, momo 0.14…0.95, onigiri 0.16…0.95, boba 0.06…0.95; were 0…1; kitVersion and 12 values over 0.2.7). Before it 0.2.7: iOS (fix/one-character-size, merged into release/1.1.2 as a4a83743) conformance/design/tokens.json: every theme's character.mascotSlots.empty = its peek (animals 96 → 62, teemoon 118 → 76; kitVersion and 7 values over 0.2.6), one size everywhere (the maintainer/2026-12-05). Before it 0.2.6: iOS (the bytes are 92f93fcd's, merged then un-merged from release/1.1.2) conformance/design/tokens.json: nap cat, pond and slow sloth's light titles darkened to 3B5C0E, 046132 and 01604E for the chat title's pill (kitVersion and 4 values over 0.2.5; the pill, the maintainer 2026-12-05 'Good', private notes). Before it 0.2.5: iOS release/1.1.2 f5530a53 conformance/design/tokens.json (contrast.capsuleInk and rules.capsuleInk: the capsule ink solved to 4.6 on its fill composited at 38/255 over every capsule card, the resolved table Android's CapsuleInk; 0.2.4 was 92fc956a, each character's ink, hides and dark glow, rules.characterSeat; teemoon peeks at 76/118 hiding 0.45, the maintainer 2026-12-03; 0.2.3 was 941daa71, cloud sheep hidden, cloudSheep and purple → teemoon, the maintainer 2026-12-03; 0.2.2 was 1d1189d8, hidden + themeMigration; 0.2.1 was 1a09fb9b, character.seat; 0.2.0 was 9492c7a0, the axes kit, 15 themes, pairCount 2620; 0.1.7 was ed5179f6, butter tin removed; 0.1.6 was ac235699; 0.1.5 was b7f76180, not vendored alone; 0.1.4 was 0bb7e26d; 0.1.3 was aa4af85f; 0.1.2 was 49e18a0d; 0.1.0 was 1e3d7be4; 0.1.1, stopFill the default's grey in
     * every theme, was not vendored) (the design-token kit, docs/DESIGN_SYSTEM.md), vendored at
     * conformance/vendor/design/tokens.json — iOS's own path under the kit root, so it reads from /design/tokens.json.
     * startingmodels 0.3.0: new, the models a setup starts on (2026-12-27; conformance/VENDOR.md).
     * keypaste 0.5.0 and keyproviders 0.3.0: the table corrected (2026-12-23; conformance/VENDOR.md). Before them 0.4.0 and 0.2.0: most providers' keys and pasted addresses (2026-12-22; conformance/VENDOR.md, iOS port pending (1.2.2)).
     * refusals 0.5.6: ollama's two "does not support thinking" rows (2026-12-22; conformance/VENDOR.md, iOS port pending (1.2.2)).
     */
    private val kitVersionByClass = mapOf("sdkerrors" to "0.2.0", "sendgate" to "0.9.15", "strings" to "0.1.0", "catalogs" to "0.5.7", "rowtitle" to "0.1.0", "chattitles" to "0.2.1", "chatfilter" to "0.2.0", "exposure" to "0.4.0", "exposurescope" to "0.3.1", "incidentwarning" to "0.5.0", "e2ee-v3" to "1.0.0", "tls" to "0.7.2", "designtokens" to "0.2.8", "strikethrough" to "0.1.0", "anthropicmessages" to "0.1.0", "keypaste" to "0.5.0", "keyproviders" to "0.3.0", "startingmodels" to "0.3.0", "bravesplit" to "0.1.0", "keyentry" to "0.1.0", "turnends" to "0.4.0", "refusals" to "0.5.6")
    private val classes = listOf("sdkerrors", "crypto", "quotes", "collateral", "sigstore", "nras", "tls", "streams", "catalogs", "brave", "signatures", "requests", "refusals", "redaction", "errorcopy", "rowtitle", "chattitles", "chatfilter", "sendgate", "exposure", "exposurescope", "incidentwarning", "e2ee-v3", "designtokens", "strings", "anthropicmessages", "keypaste", "keyproviders", "startingmodels", "bravesplit", "keyentry", "turnends")
    /** A class vendored at iOS's own path under the kit root rather than at the top. */
    private val pathByClass = mapOf("designtokens" to "design/tokens.json")

    private fun portsKitVersion(): String? {
        var dir: File? = File(".").absoluteFile
        while (dir != null && !File(dir, "ports.json").exists()) dir = dir.parentFile
        val ports = Json.parseToJsonElement(File(dir!!, "ports.json").readText()).jsonObject
        return ports["kitVersion"]?.jsonPrimitive?.content?.takeIf { it != "null" }
    }

    @Test fun everyVendoredClassCarriesThePinnedKitVersion() {
        val pinned = portsKitVersion()
        assertNotNull("ports.json pins no kitVersion — run tools/sync_conformance.py", pinned)
        for (cls in classes) {
            val path = pathByClass[cls] ?: "$cls.json"
            val stream = javaClass.getResourceAsStream("/$path")
            assertNotNull("conformance/vendor/$path is not vendored", stream)
            val doc = Json.parseToJsonElement(stream!!.reader().readText()).jsonObject
            assertEquals(cls, doc["fixtureClass"]!!.jsonPrimitive.content)
            assertEquals("teemoon-ios", doc["sourceOfTruth"]!!.jsonPrimitive.content)
            assertEquals("$cls.json kitVersion", kitVersionByClass[cls] ?: pinned, doc["kitVersion"]!!.jsonPrimitive.content)
        }
    }

    /**
     * sendgate.json's bytes (kit 0.9.15; conformance/VENDOR.md). The stamp alone can't hold them: a copy assembled here once carried
     * iOS's kitVersion and differed in one label of readNodeRule, and the 0.9.13 assembled here (a3436399…3408) carried the same number
     * as iOS's own 0.9.13 with other rows. This is iOS's file for 1.2.2, the sha256 the two platforms compare.
     */
    @Test fun sendgateIsIosKitByteForByte() {
        val bytes = javaClass.getResourceAsStream("/sendgate.json")!!.readBytes()
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("7bbe34d9e174bad60e66ff50408e5de1fa3c6988be56584ae9d22084322c66d4", sha)
    }
}
